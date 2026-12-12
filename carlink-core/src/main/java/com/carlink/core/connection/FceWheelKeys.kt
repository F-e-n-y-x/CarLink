package com.carlink.core.connection

import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Parcel
import android.util.Xml
import android.view.KeyEvent
import com.carlink.core.connection.aa.AaCommandReceiver
import com.carlink.core.connection.aa.AaProtocol
import com.carlink.core.core.Engine
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.diagnostics.FceKeys
import com.carlink.core.settings.UnifiedSettingsStore
import com.shilapi.xcertplay.CarPlayHostIntegration
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The wheel's media keys on head units with FCE firmware (Changan CS75 Plus 2023), when the sound goes
 * through CarLink (Settings › Sound, not the car's Bluetooth).
 *
 * The car never hands the wheel keys to Android: its source manager gives them to the active car
 * source, and that is its Bluetooth music (`btaudio`), which sends Next and Previous to the phone over
 * Bluetooth and takes the sound away from CarLink. CarLink hears the same keys through
 * [FceKeys] (Next, Previous and play/pause all arrive there on a CS75 Plus 2023). While a projection is connected:
 *
 * 1. CarLink asks the car's source manager (`fce_misc_service_source_ctrl`) for a source, because the
 *    car plays no sound without one ([sourceToRequest]). Both engines: an app or projection source
 *    from the car's own list (`app` on the CS75 Plus; a name that is not clearly one is never
 *    requested). Without one, Android Auto gets the car's Bluetooth music, as the wheel's Bluetooth
 *    key does, and CarPlay nothing.
 * 2. At each press it reads the car's active source (`fce_misc_service_source_msg`). The car's own
 *    sources keep the key (its Bluetooth music or call, and its players: radio, USB and the others
 *    with a screen of their own in its list), so one press never skips twice; otherwise CarLink
 *    presses the key in CarPlay or Android Auto.
 * 3. When the projection ends, a projection source it asked for is released (the car's Bluetooth stays,
 *    as after the wheel's key).
 *
 * With the sound through the car's Bluetooth nothing here sends a key or asks for a source.
 */
internal object FceWheelKeys {
    const val TAG = "Keys"
    const val SOURCE_CTRL = "fce_misc_service_source_ctrl"
    const val SOURCE_MSG = "fce_misc_service_source_msg"
    const val CTRL = "com.fce.misc.proxy.source.ISourceCtrl"
    const val MSG = "com.fce.misc.proxy.source.ISourceMsg"
    const val REQUEST_SOURCE = IBinder.FIRST_CALL_TRANSACTION // requestSource(String, boolean)
    const val RELEASE_SOURCE = IBinder.FIRST_CALL_TRANSACTION + 1 // releaseSource(String, boolean)
    const val GET_CURRENT_SOURCE = IBinder.FIRST_CALL_TRANSACTION // getCurrentSource(): String

    /** The car's own sources that keep the wheel keys: its Bluetooth music and Bluetooth calls. */
    val CAR_KEEPS = setOf("btaudio", "btphone")

    /** The car's own player sources (from its music app's SourceID); never asked for. */
    val CAR_PLAYERS = setOf("btaudio", "btphone", "usb", "hdd", "rear", "avoff")

    /** Source names CarLink may ask for, best first; a name matching none is never requested. */
    private val PROJECTION_NAMES = listOf(
        Regex("(?i)^app$"), Regex("(?i)^mirror_?link$"),
        Regex("(?i)carplay"), Regex("(?i)android.?auto|\\baa\\b"),
        Regex("(?i)mirror|projection|phonelink|link"), Regex("(?i)third|3rd"),
    )

    /** The standard key CarLink presses for a car key, or null for a key the car keeps (volume, its Bluetooth key, seek). */
    fun mediaKey(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        KeyEvent.KEYCODE_MEDIA_PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
        KeyEvent.KEYCODE_MEDIA_PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
        else -> null
    }

    /**
     * Whether CarLink presses the key: sound through CarLink, the car's active source known and not one
     * of the car's own ([carOwn], lower case: its Bluetooth, and its players from [carOwnSources]).
     */
    fun sendsKey(soundThroughCarLink: Boolean, activeSource: String?, carOwn: Set<String> = CAR_KEEPS): Boolean =
        soundThroughCarLink && !activeSource.isNullOrBlank() && activeSource.trim().lowercase().let { it !in CAR_KEEPS && it !in carOwn }

    /**
     * The car's own sources, lower case: its Bluetooth and player sources, and every entry of its list
     * with a screen of its own (radio, USB, its music app...), whose player already gets the wheel key.
     * Entries without one (`app`, `mirror_link`, `null`) are not the car's.
     */
    fun carOwnSources(entries: List<Map<String, String>>): Set<String> =
        CAR_KEEPS + CAR_PLAYERS + entries.filter { it["has_ui"]?.trim()?.lowercase() == "true" }
            .mapNotNull { it["name"]?.trim()?.lowercase()?.takeIf { n -> n.isNotEmpty() } }

    const val BT_AUDIO = "btaudio"
    private const val SETTLE_MS = 500L
    /** How long a search that found no source list is trusted before the next connection looks again. */
    private const val NOT_FOUND_MS = 10 * 60 * 1000L
    private const val WATCH_MS = 1000L

    /**
     * The source CarLink asks the car for when a projection connects, or null for none. The car plays
     * no sound without an active source (a CS75 Plus log: with none, Next reached Android Auto but nothing was
     * heard until the wheel's Bluetooth key). First choice for both engines: an app source from the
     * car's list ([projection], `app` on the CS75 Plus: the music channel, no screen of its own), so the
     * car's Bluetooth neither gets the keys nor stops the song. Without one, Android Auto gets the car's
     * Bluetooth music, as the wheel's Bluetooth key does (sound and keys on a CS75 Plus); CarPlay gets nothing,
     * because the car's Bluetooth stopped the iPhone's song at Next. Nothing during a call.
     */
    fun sourceToRequest(engine: Engine, soundThroughCarLink: Boolean, active: String?, projection: String?): String? {
        if (!soundThroughCarLink) return null
        val now = active?.trim()?.lowercase()
        val wanted = projection ?: when (engine) {
            Engine.ANDROID_AUTO -> BT_AUDIO
            Engine.CARPLAY -> return null
        }
        return if (now == wanted.lowercase() || now == "btphone") null else wanted
    }

    /** The source CarLink asks for from the car's source list (each entry's attributes), or null. */
    fun pickSource(entries: List<Map<String, String>>): String? {
        val names = entries.filter { e ->
            // No screen of its own (has_ui), an ordinary source, and the music channel when the list says.
            e["has_ui"]?.trim()?.lowercase() != "true" &&
                (e["type"]?.trim()?.lowercase() ?: "normal") == "normal" &&
                (e["channel"]?.trim()?.lowercase() ?: "music") == "music"
        }.mapNotNull { it["name"]?.trim() }.filter { it.isNotEmpty() && it.lowercase() !in CAR_PLAYERS }
        for (pattern in PROJECTION_NAMES) names.firstOrNull { pattern.containsMatchIn(it) }?.let { return it }
        return null
    }

    /** The `source_id` entries of a car source list (SourceConfigParse's XML), each as its attributes. */
    fun parseSources(input: InputStream): List<Map<String, String>> {
        val parser = Xml.newPullParser()
        parser.setInput(input, null)
        return parseSources(parser)
    }

    /** As above, from any parser (also a compiled XML resource of the car's source app). */
    fun parseSources(parser: XmlPullParser): List<Map<String, String>> {
        val found = mutableListOf<Map<String, String>>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG || parser.name != "source_id") continue
            found += (0 until parser.attributeCount).associate { parser.getAttributeName(it) to parser.getAttributeValue(it) }
        }
        return found
    }

    /** "name(type,channel,ui=…)" for the log. */
    fun describeSource(entry: Map<String, String>): String {
        val extras = listOfNotNull(entry["type"], entry["channel"], entry["has_ui"]?.let { "ui=$it" }, entry["priority"]?.let { "p=$it" })
        return "${entry["name"] ?: "?"}(${extras.joinToString(",")})"
    }

    /** Wheel keys only, so a key never waits behind the source list, a source request or the after-call wait. */
    private val keys = Executors.newSingleThreadExecutor { Thread(it, "carlink-fce-keys").apply { isDaemon = true } }
    /** Source requests and releases, the source list and the after-call check, in order. */
    private val work = Executors.newSingleThreadScheduledExecutor { Thread(it, "carlink-fce-source-work").apply { isDaemon = true } }
    @Volatile private var session: Session? = null

    /** The car's source manager: its services on the car ([BinderCarSources]), a fake in tests. */
    internal interface CarSources {
        fun present(): Boolean
        fun current(): String?
        /** requestSource: "ok" or what the car answered. */
        fun request(name: String): String
        /** releaseSource: "ok" or what the car answered. */
        fun release(name: String): String
        /** The car's source list (each entry's attributes), empty when not found. */
        fun list(app: Context): List<Map<String, String>>
    }

    @Volatile internal var carSources: CarSources = BinderCarSources

    /** The car's source list once found, kept for the process (its files do not change while the unit runs); touched on [work] only. */
    private var sources: List<Map<String, String>>? = null
    /** When the last search found no list (elapsed time), so each connection does not search again; on [work] only. */
    private var notFoundAt: Long? = null

    /** Sets the running session without starting anything (tests). */
    internal fun setSession(s: Session?) {
        session = s
    }

    /** Forgets the source list found earlier (tests). */
    internal fun forgetSourceList() {
        sources = null
        notFoundAt = null
    }

    internal class Session(val app: Context, val engine: Engine, val soundThroughCarLink: Boolean) {
        /** The source CarLink asked for and gives back at the end; touched on [work] only. */
        var requested: String? = null
        /** The app source from the car's list, asked for again after a call if the car does not go back to it. */
        @Volatile var projection: String? = null
        /** The car's own sources ([carOwnSources]); its Bluetooth and players until the list is read. */
        @Volatile var carOwn: Set<String> = CAR_KEEPS + CAR_PLAYERS
        val calls = CallResume { android.os.SystemClock.elapsedRealtime() }
    }

    /** Whether this head unit has the FCE firmware's source service (Changan CS75 Plus 2023). */
    fun present(): Boolean = carSources.present()

    /** Whether the car's source is a Bluetooth call (`btphone`) right now. */
    fun inCarCall(): Boolean = currentSource()?.trim()?.lowercase() == CallResume.CALL_SOURCE

    /** A projection connected. Does nothing where the car has no FCE key service. */
    fun start(context: Context, engine: Engine) {
        val app = context.applicationContext
        val throughCarLink = runCatching { !UnifiedSettingsStore(app).load().soundThroughCarBluetooth }.getOrDefault(false)
        val s = Session(app, engine, throughCarLink)
        session = s
        FceKeys.onKey = { event -> keys.execute { runCatching { onKey(s, event) } } }
        FceKeys.start("$engine")
        work.execute { runCatching { begin(s) } }
        watchSource(s)
    }

    /**
     * Logs each change of the car's active source while [s] runs (checked every second), so a log shows
     * what the car did when the sound stopped (its Bluetooth key, the phone's voice assistant, a call).
     */
    private fun watchSource(s: Session) {
        if (!carSources.present()) return
        Thread({
            var last = currentSource()
            while (session === s) {
                runCatching { Thread.sleep(WATCH_MS) }
                if (session !== s) break
                // A failed read (null, not the car's "null" source) is skipped: it is not a change.
                val now = currentSource() ?: continue
                if (s.soundThroughCarLink) s.calls.onMusic(musicActive(s.app))
                if (now != last) {
                    EventLog.add(TAG, "car source $last -> $now")
                    last = now
                    if (s.soundThroughCarLink) s.calls.onSource(now)?.let { token -> afterCall(s, token) }
                }
            }
        }, "carlink-fce-source").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    private fun musicActive(app: Context): Boolean = runCatching {
        (app.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).isMusicActive
    }.getOrDefault(false)

    /**
     * A call ended ([CallResume]): [CallResume.RESUME_DELAY_MS] later, CarLink's source is asked for again
     * if the car did not go back to it, and play is pressed once if the music was playing before the call
     * and has not come back by itself.
     */
    private fun afterCall(s: Session, token: Int) {
        work.schedule({
            runCatching {
                if (session !== s) return@runCatching
                val source = currentSource()
                val again = sourceToRequest(s.engine, true, source, s.projection)
                if (again != null && again != BT_AUDIO && source != null && source.trim().lowercase() != CallResume.CALL_SOURCE) {
                    val result = sourceCall(REQUEST_SOURCE, again)
                    // Given back at the end like the first request.
                    if (result == "ok") s.requested = again
                    EventLog.add(TAG, "after the call: asked the car for source $again again: $result (source $source)")
                }
                val playing = musicActive(s.app)
                if (s.calls.check(token, playing)) {
                    pressPlayAfterCall(s)
                } else if (s.calls.looksAgain(token)) {
                    EventLog.add(TAG, "after the call: the music plays again; one more look in ${CallResume.RECHECK_DELAY_MS} ms")
                    lookAgainAfterCall(s, token)
                } else {
                    EventLog.add(TAG, "after the call: play not sent (music playing $playing, another call or a newer check)")
                }
            }
        }, CallResume.RESUME_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    /** The second look after a call: the phone may stop the music it played again by itself a moment after. */
    private fun lookAgainAfterCall(s: Session, token: Int) {
        work.schedule({
            runCatching {
                if (session !== s) return@runCatching
                val playing = musicActive(s.app)
                if (s.calls.recheck(token, playing)) pressPlayAfterCall(s)
                else EventLog.add(TAG, "after the call, second look: play not sent (music playing $playing)")
            }
        }, CallResume.RECHECK_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    private fun pressPlayAfterCall(s: Session) {
        val sent = when (s.engine) {
            Engine.CARPLAY -> CarPlayHostIntegration.pressPlay()
            Engine.ANDROID_AUTO -> {
                s.app.sendBroadcast(Intent(AaProtocol.ACTION_COMMAND).setClass(s.app, AaCommandReceiver::class.java)
                    .putExtra(AaProtocol.EXTRA_COMMAND, AaProtocol.COMMAND_KEY)
                    .putExtra(AaProtocol.EXTRA_KEY_CODE, KeyEvent.KEYCODE_MEDIA_PLAY))
                true
            }
        }
        EventLog.add(TAG, "the music was playing before the call; play sent to ${s.engine}: ${if (sent) "ok" else "no session"}")
    }

    /** The projection left Connected: stop listening and give the source back. */
    fun stop() {
        val s = session
        session = null
        FceKeys.onKey = null
        FceKeys.stop()
        if (s != null) work.execute { runCatching { end(s) } }
    }

    /** Runs on [work]; internal for the tests. */
    internal fun begin(s: Session) {
        if (!carSources.present()) return
        if (!s.soundThroughCarLink) {
            EventLog.add(TAG, "${s.engine}: sound through the car's Bluetooth; the car keeps the wheel keys (source ${currentSource()})")
            return
        }
        val before = currentSource()
        // The list is looked up for CarPlay's source and logged for both engines.
        val list = sources?.also { EventLog.add(TAG, "car source list: ${it.size} entries (read at an earlier connection)") }
            ?: notFoundAt?.takeIf { android.os.SystemClock.elapsedRealtime() - it < NOT_FOUND_MS }
                ?.let { EventLog.add(TAG, "car source list: not found at an earlier connection"); emptyList() }
            ?: carSources.list(s.app).also {
                if (it.isNotEmpty()) sources = it else notFoundAt = android.os.SystemClock.elapsedRealtime()
            }
        if (list.isNotEmpty()) s.carOwn = carOwnSources(list)
        val projection = pickSource(list)
        s.projection = projection
        val name = sourceToRequest(s.engine, true, before, projection)
        if (name == null) {
            EventLog.add(TAG, "${s.engine}: nothing requested (source $before, projection source ${projection ?: "none"})")
            return
        }
        val result = sourceCall(REQUEST_SOURCE, name)
        // The car's Bluetooth source stays after the session, as after a press of the wheel's Bluetooth key.
        if (result == "ok" && name != BT_AUDIO) s.requested = name
        Thread.sleep(SETTLE_MS)
        val after = currentSource()
        EventLog.add(TAG, "${s.engine}: asked the car for source $name: $result (source $before -> $after)")
        val took = after?.trim()?.lowercase() == name.lowercase()
        // The app source did not take: Android Auto falls back to the car's Bluetooth (as the wheel's Bluetooth key does), which
        // stays after the session. The app request stays recorded: the car may take it later than
        // [SETTLE_MS], and [end] gives it back like every accepted request.
        if (name != BT_AUDIO && !took && s.engine == Engine.ANDROID_AUTO) {
            // The projection ended during the wait: no Bluetooth request for a session that is gone
            // ([end] runs after this on [work] and still gives back what was recorded).
            if (session !== s) {
                EventLog.add(TAG, "${s.engine}: the session ended before the fallback; nothing more asked for")
                return
            }
            val fallback = sourceToRequest(s.engine, true, after, null) ?: return
            val r = sourceCall(REQUEST_SOURCE, fallback)
            Thread.sleep(SETTLE_MS)
            EventLog.add(TAG, "${s.engine}: $name did not take; asked for $fallback instead: $r (source ${currentSource()})")
        }
    }

    /**
     * Gives back the source CarLink asked for, whatever the car's source is now: one left
     * behind could bring the car back to a source nobody plays. The source read just before is logged.
     * Runs on [work]; internal for the tests.
     */
    internal fun end(s: Session) {
        val name = s.requested ?: return
        s.requested = null
        val now = currentSource()
        EventLog.add(TAG, "${s.engine}: released source $name: ${sourceCall(RELEASE_SOURCE, name)} (source $now)")
    }

    private fun onKey(s: Session, event: KeyEvent) {
        if (session !== s || !s.soundThroughCarLink) return
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return
        val key = mediaKey(event.keyCode) ?: return
        val source = currentSource()
        val name = FceKeys.describe(key, event.action, 0, 0).removePrefix("fce key ").substringBefore(' ')
        if (!sendsKey(true, source, s.carOwn)) {
            EventLog.add(TAG, "$name left to the car (source $source)")
            return
        }
        val sent = when (s.engine) {
            Engine.CARPLAY -> CarPlayHostIntegration.pressMediaKey(key)
            Engine.ANDROID_AUTO -> {
                s.app.sendBroadcast(Intent(AaProtocol.ACTION_COMMAND).setClass(s.app, AaCommandReceiver::class.java)
                    .putExtra(AaProtocol.EXTRA_COMMAND, AaProtocol.COMMAND_KEY)
                    .putExtra(AaProtocol.EXTRA_KEY_CODE, key))
                true
            }
        }
        EventLog.add(TAG, "$name sent to ${s.engine}: ${if (sent) "ok" else "no session"} (source $source)")
    }

    // ------------------------------------------------------------------ the car's source manager

    private fun service(name: String): IBinder? = runCatching {
        Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, name) as? IBinder
    }.getOrNull()

    /** The car's active source name, or null when it cannot be read. */
    private fun currentSource(): String? = carSources.current()

    /** requestSource / releaseSource with the flag false; "ok" or what the car answered. */
    private fun sourceCall(code: Int, name: String): String =
        if (code == RELEASE_SOURCE) carSources.release(name) else carSources.request(name)

    /** The car's services through Android's ServiceManager. */
    private object BinderCarSources : CarSources {
        override fun present(): Boolean = service(SOURCE_MSG) != null
        override fun current(): String? = binderCurrentSource()
        override fun request(name: String): String = binderSourceCall(REQUEST_SOURCE, name)
        override fun release(name: String): String = binderSourceCall(RELEASE_SOURCE, name)
        override fun list(app: Context): List<Map<String, String>> = sourceList(app)
    }

    private fun binderCurrentSource(): String? {
        val binder = service(SOURCE_MSG) ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(MSG)
            binder.transact(GET_CURRENT_SOURCE, data, reply, 0)
            reply.readException()
            reply.readString()
        } catch (_: Exception) {
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun binderSourceCall(code: Int, name: String): String {
        val binder = service(SOURCE_CTRL) ?: return "no service"
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(CTRL)
            data.writeString(name)
            data.writeInt(0)
            binder.transact(code, data, reply, 0)
            reply.readException()
            "ok"
        } catch (e: Exception) {
            "refused ${e.javaClass.simpleName}"
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** The car's source list: the first XML with `source_id` entries in its system folders or its FCE apps. */
    private fun sourceList(app: Context): List<Map<String, String>> {
        var looked = 0
        for ((where, read) in sourceCandidates(app)) {
            looked++
            val entries = runCatching { read() }.getOrDefault(emptyList())
            if (entries.isEmpty()) continue
            EventLog.add(TAG, "car source list $where: " + entries.take(MAX_LOGGED).joinToString(" ") { describeSource(it) } +
                if (entries.size > MAX_LOGGED) " +${entries.size - MAX_LOGGED} more" else "")
            return entries
        }
        EventLog.add(TAG, "car source list not found ($looked files looked at)")
        return emptyList()
    }

    private const val MAX_LOGGED = 40
    private const val MAX_FILE_BYTES = 256 * 1024L
    private const val MAX_FILES = 600
    private const val MARKER = "source_id"
    private val FCE_PACKAGE = Regex("(?i)^com\\.fce\\.|coagent|chinatsp")
    private val CONFIG_DIRS = listOf("/system/etc", "/vendor/etc", "/product/etc", "/odm/etc", "/oem/etc", "/system/usr", "/vendor/usr")

    /** Plain XML files that mention `source_id`, then the FCE apps' XML (plain assets and raw files, and compiled res/xml). */
    private fun sourceCandidates(app: Context): Sequence<Pair<String, () -> List<Map<String, String>>>> = sequence {
        var files = 0
        for (dir in CONFIG_DIRS) {
            val list = runCatching {
                File(dir).walkTopDown().maxDepth(5)
                    .filter { it.isFile && it.name.endsWith(".xml", true) && it.length() in 1..MAX_FILE_BYTES }.toList()
            }.getOrDefault(emptyList())
            for (f in list) {
                if (++files > MAX_FILES) break
                val text = runCatching { f.readText() }.getOrNull() ?: continue
                if (text.contains(MARKER)) yield(f.path to { parseSources(text.byteInputStream()) })
            }
        }
        val packages = runCatching { app.packageManager.getInstalledApplications(0) }.getOrDefault(emptyList())
            .filter { FCE_PACKAGE.containsMatchIn(it.packageName) }
        for (info in packages) {
            val apk = info.sourceDir ?: continue
            val pkg = info.packageName
            // One open of the APK: the plain XML that mentions the marker, and the names of its compiled XML.
            val plain = mutableListOf<Pair<String, String>>()
            val compiled = mutableListOf<String>()
            runCatching {
                java.util.zip.ZipFile(apk).use { zip ->
                    for (entry in zip.entries().asSequence()) {
                        if (entry.isDirectory || !entry.name.endsWith(".xml") || entry.size !in 1..MAX_FILE_BYTES) continue
                        when {
                            entry.name.startsWith("assets/") || entry.name.startsWith("res/raw") -> {
                                val text = runCatching { zip.getInputStream(entry).bufferedReader().use { it.readText() } }.getOrNull()
                                if (text != null && text.contains(MARKER)) plain += entry.name to text
                            }
                            entry.name.startsWith("res/xml") -> compiled += entry.name
                        }
                    }
                }
            }
            for ((name, text) in plain) yield("$pkg:$name" to { parseSources(text.byteInputStream()) })
            for (name in compiled) yield("$pkg:$name" to {
                val res = app.createPackageContext(pkg, 0).resources
                val id = res.getIdentifier(name.substringAfterLast('/').removeSuffix(".xml"), "xml", pkg)
                if (id == 0) emptyList() else res.getXml(id).let { x -> try { parseSources(x) } finally { x.close() } }
            })
        }
    }
}
