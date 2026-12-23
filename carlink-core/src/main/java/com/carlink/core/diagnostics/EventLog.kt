package com.carlink.core.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * CarLink's own connection events (detection, engine hand-offs, decisions), kept in memory in
 * the main process so Diagnostics can show them next to the engines' logs. A small ring buffer,
 * mirrored to `files/logs/carlink.log` once [attachFile] is called (Android's own log rotates
 * within minutes on busy devices, so connection timings were lost). Addresses are masked before
 * they are stored.
 *
 * Call [add] from anywhere in the main process; it is cheap and thread-safe.
 */
object EventLog {
    const val CAPACITY = 400

    data class Entry(val timeMillis: Long, val tag: String, val message: String)

    private val lock = Any()
    private val buffer = ArrayDeque<Entry>(CAPACITY)
    private val _entries = MutableStateFlow<List<Entry>>(emptyList())

    /** Oldest first. */
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    @Volatile private var file: java.io.File? = null

    /** The first entry this process wrote to carlink.log: what the file holds before it is an earlier process's. Null when none yet. */
    @Volatile var firstSaved: Entry? = null
        private set

    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "carlink-eventlog").apply { isDaemon = true } }
    private const val FILE_LIMIT_BYTES = 1_000_000L

    /** Mirrors every entry to [dir]/carlink.log ("epochMillis [tag] message"), keeping one previous file. */
    fun attachFile(dir: java.io.File) {
        dir.mkdirs()
        file = java.io.File(dir, "carlink.log")
    }

    fun add(tag: String, message: String) = add(tag, message, System.currentTimeMillis())

    /** [add] with an explicit time (tests, imported entries). */
    fun add(tag: String, message: String, timeMillis: Long) {
        val entry = Entry(timeMillis, tag, LogMasking.mask(message))
        file?.let { target ->
            synchronized(lock) { if (firstSaved == null) firstSaved = entry }
            writer.execute {
                runCatching {
                    if (target.length() > FILE_LIMIT_BYTES) target.renameTo(java.io.File(target.parentFile, "carlink.previous.log"))
                    target.appendText("${entry.timeMillis} [${entry.tag}] ${entry.message}\n")
                }
            }
        }
        synchronized(lock) {
            if (buffer.size == CAPACITY) buffer.removeFirst()
            buffer.addLast(entry)
            _entries.value = buffer.toList()
        }
    }

    fun clear() = synchronized(lock) {
        buffer.clear()
        _entries.value = emptyList()
    }
}

/**
 * Masks hardware addresses the way DiAuto's report does ("[address]"), and the value of anything
 * written as `password=…`, `passphrase: …` or `psk=…` ("[hidden]"), the car's position ("[position]"),
 * and network and phone names where the engines' messages put one ("[name]"). The engines already drop such
 * lines when they write them; this covers CarLink's own log, their failure texts and older files.
 * A name standing anywhere else is hidden by [Names], from what this stereo knows.
 */
object LogMasking {
    // `[-:]`, not `[:-]`: Android's ICU regex reads `[:` as a POSIX class and fails to compile.
    private val mac = Regex("(?i)(?<![0-9a-f:])(?:[0-9a-f]{2}[-:]){5}[0-9a-f]{2}(?![0-9a-f:])")
    // "passphrase=true" says whether there was one: that is the evidence, not the secret.
    private val secret = Regex("(?i)\\b(password|passphrase|passwd|psk|pre.?shared.?key|wpa.?key)(\\s*(?:=|:)\\s*)(?!(?:true|false)(?:[\\s,;)]|$))(\"[^\"]*\"|'[^']*'|[^\\s,;)]+)")

    // Where the car is: Android's Location.toString() (to the end of the line, it nests brackets), NMEA
    // sentences as text and as the bytes DiPlay's iAP2 trace printed, and named coordinates.
    private val location = Regex("(\\bLocation\\[\\w* ?).*")
    private val nmea = Regex("\\$?\\b[A-Z]{2}(?:GGA|RMC|GLL|GNS),[0-9A-Za-z.,*+-]*")
    private val nmeaBytes = Regex("(?i)\\b24 [0-9a-f]{2} [0-9a-f]{2} (?:47 47 41|52 4d 43)\\b.*")
    private val coordinate = Regex("(?i)(\\b(?:lat|lon|lng)|(?:latitude|longitude)[a-z0-9]*)(\"?\\s*[=:]\\s*)[-+]?(?:[0-9]+[.,][0-9]+|[0-9]{6,})")

    private val serial = Regex("(?i)\\b(serial(?:[ _-]?(?:no|number))?|ro\\.serialno)(\\s*[=:]\\s*)(?!(?:true|false)(?:[\\s,;)]|$))[^\\s,;)]+")

    // ---- Names, by the messages that carry them ------------------------------------------

    private val ssidKey = Regex("(?i)\\bssid\\s*[=:]\\s*")
    private val nextField = Regex(",\\s+[A-Za-z][A-Za-z ]{0,11}[=:]")
    private val sessionTag = Regex(" #s\\d+$")
    /** What stands where a network's name would be: it says there was none, or whether there was one. */
    private val noName = Regex("^(?:(?:null|<null>|<none>|unchanged|\\[name]|\\[saved value])(?=[\\s,;.)]|$)|(?:true|false)(?= \\w+=|[,;)]|$)|$)")

    // "Manual hotspot SSID does not match the active local AP configuration: 'X'" (ManualHotspotManager), however it
    // is wrapped, and "ssid='X'" (WirelessHotspotInfo). To the last quote: a name can hold one.
    private val quotedSsid = Regex("(?im)(\\bssid\\b[^,\\n]*?[\\s=(:]')(?:.*'|.*?(?= #s\\d+$|$))")
    // Wi-Fi Direct groups are always DIRECT-xy-<device name>, spaces included (WifiDirectManager, P2pGroupIdentityPolicy, AaCommandHandler).
    private val p2pName = Regex("(?m)\\bDIRECT-.*?(?= - that group| is already up| again,| is drawn now| left after|\\)(?:[,;.]|$)| #s\\d+$|$)")
    private val checkedWifi = Regex("(Checking WiFi: ).*")
    // CarPlayController, more than one iPhone connected: "Name ([address]), Other ([address])".
    private val iPhoneList = Regex("(?m)(Multiple connected iPhones found: )(?!\\[names])(?:.*\\(\\[address]\\)|.*?(?= #s\\d+$|$))")

    private val nameBeforeAddress =
        Regex("(?i)\\b(poking|from|for|to|waking|leaving|connected:|device:) (?!unnamed \\(|the phone \\(|device: |\\[)(.{1,80}?)(?= \\(\\[address])")
    private val nameAfterAddress = Regex("(\\[address] \\()(.{1,80}?)(?=\\) to the list)")
    private val nameBeforeVia = Regex("((?:connect\\(\\) for|poked) )(?!\\[)(.{1,80}?)(?= via )")
    private val manualPoke = Regex("([Mm]anual poke to )(?!\\[)(.{1,80}?)(?=\\.\\.\\.| finished)")
    private val phoneSubject = Regex("(NativeAA: )(?!the phone |\\[)(.{1,80}?)(?= was woken over| has not started Android Auto, and| is on this unit's Bluetooth)")
    private val zbtPhone = Regex("(Phone: connected \\()(.*?)(?=\\), (?:Android Auto|but not as))")
    private val modulePhone = Regex("(module phone=)(?!null\\b).*")
    private val localName = Regex("(Local name: )(.*?)(?=, Address:)")
    private val communicationDevice = Regex("(communication device: |setCommunicationDevice result: \\w+ for device: )(.*?)(?= \\(\\d+\\)|$)")
    private val nearby = Regex("(NearbyManager: (?:Endpoint FOUND|Comparing|MATCH|Connection INITIATED|Saving)).*")
    // The phone's own name; its make and model follow in "brand=" and are what a report needs.
    private val discovered = Regex("(Service Discovery Request: )(.*?)(?= brand=)")

    fun mask(text: String): String = maskNames(maskNetworkNames(text)
        .replace(mac, "[address]")
        .replace(location) { "${it.groupValues[1]}[position]" }
        .replace(nmea, "[position]").replace(nmeaBytes, "[position]")
        .replace(coordinate) { "${it.groupValues[1]}${it.groupValues[2]}[position]" }
        .replace(secret) { "${it.groupValues[1]}${it.groupValues[2]}[hidden]" }
        .replace(serial) { "${it.groupValues[1]}${it.groupValues[2]}[hidden]" })

    private fun maskNames(text: String): String {
        var out = text
        fun hide(pattern: Regex, hint: String, end: String = "") {
            if (hint in out) out = out.replace(pattern) { "${it.groupValues[1]}[name]$end" }
        }
        if ("DIRECT-" in out) out = out.replace(p2pName, "[name]")
        if (out.contains("ssid", ignoreCase = true)) out = out.replace(quotedSsid) { "${it.groupValues[1]}[name]'" }
        if ("Multiple connected iPhones" in out) out = out.replace(iPhoneList) { "${it.groupValues[1]}[names]" }
        if (" ([address]" in out) out = out.replace(nameBeforeAddress) { "${it.groupValues[1]} [name]" }
        hide(checkedWifi, "Checking WiFi: ")
        hide(nameAfterAddress, " to the list")
        hide(nameBeforeVia, " via ")
        hide(manualPoke, "anual poke to ")
        hide(phoneSubject, "NativeAA: ")
        hide(zbtPhone, "Phone: connected (")
        hide(modulePhone, "module phone=")
        hide(localName, "Local name: ")
        hide(communicationDevice, "ommunication")
        hide(nearby, "NearbyManager: ")
        hide(discovered, "Service Discovery Request: ")
        return out
    }

    /**
     * Hides the name after each "SSID=" / "SSID:". A name runs to the next ", Key=" field, else to the
     * end of its line (the session tag stays): a name can hold a comma or a bracket, and reading too far
     * only hides more. "null" and its relatives stay as written (they say there was no name).
     */
    internal fun maskNetworkNames(text: String): String {
        var key = ssidKey.find(text) ?: return text
        val out = StringBuilder()
        var from = 0
        while (true) {
            val start = key.range.last + 1
            val lineEnd = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            val line = text.substring(start, lineEnd)
            val none = noName.find(line)
            val end = start + when {
                none != null -> none.range.last + 1
                else -> nextField.find(line)?.range?.first ?: sessionTag.find(line)?.range?.first ?: line.length
            }
            out.append(text, from, start).append(if (none != null) text.substring(start, end) else "[name]")
            from = end
            key = ssidKey.find(text, from) ?: break
        }
        return out.append(text, from, text.length).toString()
    }

    /**
     * The names and passwords this stereo knows (paired and known phones, its networks), hidden wherever they
     * stand. Whole words only, and never a word the log itself needs: an iPhone named "iPhone" or a network
     * named "Home" would take the sense out of every line.
     */
    class Names(names: Collection<String>, secrets: Collection<String> = emptyList()) {
        private val name = pattern(names.map { it.trim() }.filter(::telling))
        private val secret = pattern(secrets.filter { it.length >= 8 })

        fun hide(text: String): String {
            var out = if (secret == null) text else text.replace(secret, "[hidden]")
            // The make and model, which are often the phone's name too, are what this line is for; mask() took the name.
            if (name != null && "Service Discovery Request: " !in out) out = out.replace(name, "[name]")
            return out
        }

        /** Whether hiding [name] takes away the name and not the log's own words, counts and ports. */
        private fun telling(name: String): Boolean = when {
            name.lowercase() in ordinary || genericPhone.matches(name) -> false
            name.all { it.isDigit() } -> name.length > 6
            // Two Latin characters stand in too many words; two Chinese ones are a whole name.
            else -> name.length >= 3 || (name.codePointCount(0, name.length) == 2 && name.any(::foreign))
        }

        private fun pattern(words: List<String>): Regex? = words.distinct().sortedByDescending { it.length }.takeIf { it.isNotEmpty() }
            ?.joinToString("|") { word ->
                // The log's own text is Latin: another script's name ends where it ends, with or without a space.
                (if (foreign(word.first())) "" else "(?<![\\p{L}\\p{N}])") + Regex.escape(word) + (if (foreign(word.last())) "" else "(?![\\p{L}\\p{N}])")
            }?.let { Regex(it, RegexOption.IGNORE_CASE) }

        private fun foreign(c: Char) = c.isLetter() && Character.UnicodeScript.of(c.code) != Character.UnicodeScript.LATIN

        private companion object {
            val genericPhone = Regex("(?i)(iPhone|iPad|Android( phone)?)( \\(\\d+\\))?")
            /** Words CarLink's and the engines' own lines are made of. */
            val ordinary = ("""
                phone car auto carplay carlink wifi wi-fi wireless hotspot bluetooth usb home stereo network name direct null true false
                start starting started stop stopped stopping restart retry failed failure error exception connected connecting connection connect
                disconnect disconnected ready running active enabled disabled available unavailable open closed lost found left ended
                video audio media music stream sound volume call calls navigation microphone mic speaker focus playback decoder codec frame hevc
                screen display surface window picture overlay projection view size resolution map cluster hud dashboard night day
                service server client session request response message channel control setup handshake discovery endpoint gateway port socket
                state status mode type event action result reason step stage attempt probe scan group band link transport interface module
                device devices driver user system engine app android google apple mobile smartphone tablet radio adapter accessory unit host
                headunit version build config settings permission location sensor gps battery key keys button wheel input output
                native debug test default unknown unnamed none normal standard manual automatic internal external main root
                sdk api adb vpn hfp obd diplay diauto nativeaa airplay zlink 5ghz 2.4ghz
            """.trim().split(Regex("\\s+")) + "android auto").toSet()
        }
    }
}
