package com.carlink.core.connection

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.util.Log
import com.andrerinas.openheadunit.connection.carkey.fyt.ModuleCallback
import com.andrerinas.openheadunit.connection.carkey.fyt.RemoteModule
import com.andrerinas.openheadunit.connection.carkey.fyt.RemoteToolkit
import com.carlink.core.core.Engine
import com.carlink.core.detect.HeadUnitDetector
import com.carlink.core.detect.SystemProps
import com.carlink.core.diagnostics.EventLog

/**
 * What CarLink tells an FYT head unit (com.syu.ms) around a projection session. Static research of
 * FYT's UIS7862 firmware (re-headunit-apps/reports/fyt-system-apps.md, fyt-carlink.md):
 * - FYT's own projection app releases the phone on `com.syu.carlink.disconnect` (exported, no permission);
 * - toolkit module 0 cmd 0 [10] makes the "third-party player" (APPID 10) FYT's audio source, so FYT
 *   stops its radio/BT music and sends wheel media keys and the knob to the active MediaSession;
 *   cmd 0 [n] switches to source n, [-1] back to ms's previous one. [FytAudioSource] decides when and
 *   to what (#126): claimed once the session has its picture, given back to the source it replaced
 *   when the session ends (not for a wireless recovery pause) or once no projection is left;
 * - FYT's floating button covers the projection; `android.fyt.action.HIDE`/`SHOW` toggles it;
 * - module 2 (Bluetooth) cmd 13 cuts and restores the stereo's own phone link ([sendPhoneLinkCut],
 *   [FytPhoneLinkCut]); its updates 9 (phone state) and 13 (play state) are logged during sessions, and so is
 *   module 0's update 0, the current audio source (APPID): whether a call moves it away from the radio (#126).
 * Every call is best effort: on other firmware the targets are missing and nothing happens.
 *
 * Toolkit bindings: each command (APPID, link cut, driver side) binds, sends and unbinds on its own. Only the
 * Bluetooth watch holds one for the session: bound at [engaged] (engine), kept through a wireless recovery
 * pause, unregistered and unbound at [engaged] (null) without keepSource.
 */
internal class FytHeadUnit(context: Context) {
    private val app = context.applicationContext
    private val source = FytAudioSource(object : FytAudioSource.Store {
        private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Written before the command (commit): a kill right after must still owe the release.
        override var owed: Boolean
            get() = prefs.getBoolean(KEY_OWED, false)
            set(v) { prefs.edit().putBoolean(KEY_OWED, v).commit() }
        override var restore: Int?
            get() = prefs.getInt(KEY_RESTORE, -1).takeIf { it >= 0 }
            set(v) { prefs.edit().apply { if (v == null) remove(KEY_RESTORE) else putInt(KEY_RESTORE, v) }.commit() }
    })
    /** The Bluetooth watch's session-long toolkit binding; null when no session is engaged. */
    private var btBinding: ServiceConnection? = null
    private var btModule: RemoteModule? = null
    private var mainModule: RemoteModule? = null
    private val btLog = BtUpdateLog { EventLog.add("CarLink", it) }
    private val btWatch = object : ModuleCallback.Stub() {
        override fun update(updateCode: Int, ints: IntArray?, floats: FloatArray?, strings: Array<String>?) {
            btLog.update(updateCode, ints)
            val state = ints?.firstOrNull()?.takeIf { updateCode == BtUpdateLog.PHONE_STATE } ?: return
            Handler(Looper.getMainLooper()).post { FytZLinkBridge.onStereoPhoneState(state) } // binder thread here
        }
    }

    /** [keepSource]: a wireless recovery pause, the session goes on and keeps the audio source. */
    fun engaged(engine: Engine?, keepSource: Boolean = false) {
        if (engine != null) start() else stop(keepSource)
    }

    /** The session has its picture, so its audio can play: take the source (#126). */
    fun connected(engine: Engine) = apply(source.connected(currentAppId()), "${engine.name} connected")

    /** No projection from before this process's start remains: give back a source it still held. */
    fun noProjectionLeft() = apply(source.ended(currentAppId()), "no projection left from before this process started")

    private fun start() {
        // Only where that app may be running: starting its service would wake a force-stopped one, which then
        // reads the Bluetooth module's port that CarLink is about to use (#126).
        val stock = com.andrerinas.openheadunit.connection.blink.StockCarLink
        if (stock.state(app.packageManager) != com.andrerinas.openheadunit.connection.blink.StockCarLink.State.STOPPED) {
            runCatching { app.startService(Intent(STOCK_DISCONNECT).setPackage(STOCK_APP)) }
        }
        floatingButton(show = false)
        watchBluetooth()
    }

    /**
     * [keepSource] (a wireless recovery pause) keeps the Bluetooth watch as well as the source: the session goes
     * on, and the pause is when com.syu.ps may relink the phone by itself (a link loss), the very thing the watch
     * is there to see. Every way out of the pause ends in [engaged] (null) without keepSource, which unbinds.
     */
    private fun stop(keepSource: Boolean) {
        floatingButton(show = true)
        if (keepSource) return
        apply(source.ended(currentAppId()), "the session ended")
        unwatchBluetooth()
    }

    /**
     * Logs whether the stereo's own Bluetooth saw a call or plays music while a session runs (#126). One
     * binding per session: a second [engaged] (engine) without an end between (the resume after a recovery
     * pause, a path switch) finds it bound and keeps it, so nothing is bound or registered twice.
     */
    private fun watchBluetooth() {
        if (btBinding != null) return
        btLog.reset()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (btBinding !== this) return // unwatched before it connected
                runCatching {
                    val module = RemoteToolkit.Stub.asInterface(binder).getRemoteModule(MODULE_BT) ?: error("no Bluetooth module")
                    BT_WATCHED.forEach { module.register(btWatch, it, 1) }
                    btModule = module
                }.onFailure { Log.w(TAG, "Bluetooth module register failed", it) }
                runCatching {
                    mainModule = RemoteToolkit.Stub.asInterface(binder).getRemoteModule(MODULE_MAIN)
                        ?.also { it.register(btWatch, BtUpdateLog.APP_ID, 1) }
                }.onFailure { Log.w(TAG, "main module register failed", it) }
            }
            // ms died and took the registrations with it; a restarted ms connects again and is registered anew.
            override fun onServiceDisconnected(name: ComponentName) { if (btBinding === this) { btModule = null; mainModule = null } }
        }
        val bound = runCatching {
            app.bindService(Intent().setClassName(MS_PACKAGE, MS_TOOLKIT), connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (bound) btBinding = connection else runCatching { app.unbindService(connection) }
    }

    private fun unwatchBluetooth() {
        btModule?.let { module -> BT_WATCHED.forEach { runCatching { module.unregister(btWatch, it) } } }
        btModule = null
        mainModule?.let { runCatching { it.unregister(btWatch, BtUpdateLog.APP_ID) } }
        mainModule = null
        btBinding?.let { runCatching { app.unbindService(it) } }
        btBinding = null
    }

    private fun currentAppId(): Int? = SystemProps.get(PROP_APP_ID)?.trim()?.toIntOrNull()

    private fun apply(step: FytAudioSource.Step, why: String) {
        when (step) {
            FytAudioSource.Step.None -> Unit
            is FytAudioSource.Step.Skip -> EventLog.add("CarLink", "FYT: audio source not given back ($why): ${step.note}")
            is FytAudioSource.Step.Send -> sendAppId(step.value) { ok ->
                EventLog.add("CarLink", "FYT: APPID ${step.value} requested ($why; ${step.note}): $ok")
            }
        }
    }

    /** One toolkit binding per command: bind, send module 0 cmd 0 [value], unbind (ms keeps the APPID). */
    private fun sendAppId(value: Int, done: (Boolean) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        var finished = false
        lateinit var connection: ServiceConnection
        fun finish(ok: Boolean) {
            if (finished) return
            finished = true
            runCatching { app.unbindService(connection) }
            done(ok)
        }
        connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                finish(runCatching { mainCmd(binder, CMD_APP_ID, value) }.onFailure { Log.w(TAG, "toolkit cmd failed", it) }.isSuccess)
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val bound = runCatching {
            app.bindService(Intent().setClassName(MS_PACKAGE, MS_TOOLKIT), connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (bound) main.postDelayed({ finish(false) }, READ_WINDOW_MILLIS) else finish(false)
    }

    /**
     * Reads the CAN driver side once (canbus module 7, update 1003 `U_DRIVER_ON_RIGHT`, replayed on
     * register; fyt-carlink.md §4b) with DiAuto's toolkit binder classes, then unbinds. [onResult]
     * runs on the main thread, at most once; never where the stereo has no CAN box answering.
     */
    fun readDriverSide(onResult: (right: Boolean) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        var module: RemoteModule? = null
        var done = false
        val callback = object : ModuleCallback.Stub() {
            override fun update(updateCode: Int, ints: IntArray?, floats: FloatArray?, strings: Array<String>?) {
                val value = ints?.firstOrNull()?.takeIf { updateCode == UPDATE_DRIVER_ON_RIGHT } ?: return
                main.post { if (!done) { done = true; onResult(value != 0) } }
            }
        }
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                runCatching {
                    module = RemoteToolkit.Stub.asInterface(binder).getRemoteModule(MODULE_CANBUS)
                    module?.register(callback, UPDATE_DRIVER_ON_RIGHT, 1)
                }.onFailure { Log.w(TAG, "canbus register failed", it) }
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val bound = runCatching {
            app.bindService(Intent().setClassName(MS_PACKAGE, MS_TOOLKIT), connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        main.postDelayed({
            done = true
            runCatching { module?.unregister(callback, UPDATE_DRIVER_ON_RIGHT) }
            runCatching { app.unbindService(connection) }
        }, if (bound) READ_WINDOW_MILLIS else 0L)
    }

    /**
     * Module 2 (Bluetooth) cmd 13 [1] cuts the stereo's own HFP and A2DP link to the phone without unpairing it;
     * [0] reconnects the last phone (com.syu.ps ModuleBt C_LINK_CUT; fyt-system-apps.md §4). Its own short
     * binding, so it also works with no session (the restore at start-up). [done] runs once, on the main thread.
     */
    fun sendPhoneLinkCut(cut: Boolean, done: (Boolean) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        var answered = false
        fun answer(ok: Boolean) = main.post { if (!answered) { answered = true; done(ok) } }
        lateinit var connection: ServiceConnection
        connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val ok = runCatching {
                    (RemoteToolkit.Stub.asInterface(binder).getRemoteModule(MODULE_BT) ?: error("no Bluetooth module"))
                        .cmd(CMD_LINK_CUT, intArrayOf(if (cut) 1 else 0))
                }.onFailure { Log.w(TAG, "link cut cmd failed", it) }.isSuccess
                answer(ok)
                main.post { runCatching { app.unbindService(connection) } }
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val bound = runCatching {
            app.bindService(Intent().setClassName(MS_PACKAGE, MS_TOOLKIT), connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) {
            runCatching { app.unbindService(connection) }
            answer(false)
            return
        }
        main.postDelayed({
            if (!answered) runCatching { app.unbindService(connection) }
            answer(false)
        }, LINK_CUT_TIMEOUT_MILLIS)
    }

    private fun floatingButton(show: Boolean) {
        runCatching { app.startService(Intent(if (show) BUTTON_SHOW else BUTTON_HIDE).setPackage(BUTTON_APP)) }
    }

    /** IRemoteToolkit.getRemoteModule(0).cmd(code, [value]) — the binder layout DiAuto's carkey/fyt client uses. */
    private fun mainCmd(toolkitBinder: IBinder, code: Int, value: Int) {
        val module = transact(toolkitBinder, TOOLKIT_DESCRIPTOR, 1) { writeInt(MODULE_MAIN) }.let { reply ->
            try { reply.readException(); reply.readStrongBinder() } finally { reply.recycle() }
        } ?: error("no main module")
        transact(module, MODULE_DESCRIPTOR, 1) {
            writeInt(code)
            writeIntArray(intArrayOf(value))
            writeFloatArray(null)
            writeStringArray(null)
        }.let { reply -> try { reply.readException() } finally { reply.recycle() } }
    }

    private inline fun transact(binder: IBinder, descriptor: String, code: Int, write: Parcel.() -> Unit): Parcel {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(descriptor)
            data.write()
            binder.transact(code, data, reply, 0)
            return reply
        } catch (e: Exception) {
            reply.recycle()
            throw e
        } finally {
            data.recycle()
        }
    }

    companion object {
        private const val TAG = "CarLink-FYT"
        private const val STOCK_APP = "com.syu.carlink"
        private const val STOCK_DISCONNECT = "com.syu.carlink.disconnect"
        private const val BUTTON_APP = "com.fyt.screenbutton"
        private const val BUTTON_HIDE = "android.fyt.action.HIDE"
        private const val BUTTON_SHOW = "android.fyt.action.SHOW"
        /** FYT's MainServer; [FytZLinkBridge] announces CarPlay to it as zLink. */
        internal const val MS_PACKAGE = "com.syu.ms"
        private const val MS_TOOLKIT = "app.ToolkitService"
        private const val TOOLKIT_DESCRIPTOR = "com.syu.ipc.IRemoteToolkit"
        private const val MODULE_DESCRIPTOR = "com.syu.ipc.IRemoteModule"
        private const val MODULE_MAIN = 0
        private const val CMD_APP_ID = 0
        private const val PROP_APP_ID = "sys.app_id" // ms writes the current APPID here (p0/d.java:3755)
        private const val PREFS = "carlink_fyt"
        private const val KEY_OWED = "audio_source_owed"
        private const val KEY_RESTORE = "audio_source_restore"
        private const val MODULE_CANBUS = 7
        private const val UPDATE_DRIVER_ON_RIGHT = 1003
        private const val READ_WINDOW_MILLIS = 5_000L
        private const val MODULE_BT = 2
        /** com.syu.ps C_LINK_CUT: [1] cut the phone's HFP/A2DP, [0] reconnect the last phone. */
        private const val CMD_LINK_CUT = 13
        private const val LINK_CUT_TIMEOUT_MILLIS = 5_000L
        /** Module 2 updates: 9 the hands-free phone state, 13 the play state (fyt-carlink.md §4b). */
        private val BT_WATCHED = intArrayOf(BtUpdateLog.PHONE_STATE, BtUpdateLog.PLAY_STATE)

        /** Null off FYT firmware, so other head units never see these calls. */
        fun createIfFyt(context: Context): FytHeadUnit? = if (HeadUnitDetector.isFyt) FytHeadUnit(context) else null

        /** The phone-link cut, only on FYT units with MainServer (cmd 13 goes through its toolkit). */
        fun phoneLinkCutIf(
            fyt: Boolean,
            mainServer: Boolean,
            flag: FytPhoneLinkCut.Flag,
            send: (Boolean, (Boolean) -> Unit) -> Unit,
            log: (String) -> Unit = {},
            schedule: (Long, () -> Unit) -> () -> Unit = { delay, block ->
                val main = Handler(Looper.getMainLooper())
                val run = Runnable(block)
                main.postDelayed(run, delay)
                ({ main.removeCallbacks(run) })
            },
        ): FytPhoneLinkCut? = if (fyt && mainServer) FytPhoneLinkCut(flag, send, log, schedule) else null
    }
}

/**
 * Module 2 updates and module 0's audio source in the log, rate-limited: a value only when it changes, and at most
 * [MAX_LINES] lines per code per session (the play state can flicker).
 */
internal class BtUpdateLog(private val log: (String) -> Unit) {
    private val last = HashMap<Int, String>()
    private val lines = HashMap<Int, Int>()

    @Synchronized fun reset() {
        last.clear()
        lines.clear()
    }

    @Synchronized fun update(code: Int, ints: IntArray?) {
        val name = NAMES[code] ?: return
        val value = ints?.joinToString(",", "[", "]") ?: "[]"
        if (last.put(code, value) == value) return
        val count = (lines[code] ?: 0) + 1
        lines[code] = count
        when {
            count < MAX_LINES -> log("FYT: $name = $value")
            count == MAX_LINES -> log("FYT: $name = $value; further changes not logged")
        }
    }

    companion object {
        const val APP_ID = 0
        const val PHONE_STATE = 9
        const val PLAY_STATE = 13
        const val MAX_LINES = 20
        private val NAMES = mapOf(
            APP_ID to "audio source APPID (0/$APP_ID)", // 1 radio, 2 phone, 3 Bluetooth music, 10 Android apps, 15 a projected call
            PHONE_STATE to "stereo Bluetooth phone state (2/$PHONE_STATE)",
            PLAY_STATE to "stereo Bluetooth play state (2/$PLAY_STATE)",
        )
    }
}
