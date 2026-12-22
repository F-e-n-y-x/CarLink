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
import com.carlink.core.diagnostics.EventLog

/**
 * What CarLink tells an FYT head unit (com.syu.ms) around a projection session. Static research of
 * FYT's UIS7862 firmware (re-headunit-apps/reports/fyt-system-apps.md, fyt-carlink.md):
 * - FYT's own projection app releases the phone on `com.syu.carlink.disconnect` (exported, no permission);
 * - toolkit module 0 cmd 0 [10] makes the "third-party player" (APPID 10) FYT's audio source, so FYT
 *   stops its radio/BT music and sends wheel media keys and the knob to the active MediaSession;
 * - FYT's floating button covers the projection; `android.fyt.action.HIDE`/`SHOW` toggles it;
 * - module 2 (Bluetooth) cmd 13 cuts and restores the stereo's own phone link ([sendPhoneLinkCut],
 *   [FytPhoneLinkCut]); its updates 9 (phone state) and 13 (play state) are logged during sessions.
 * Every call is best effort: on other firmware the targets are missing and nothing happens.
 */
internal class FytHeadUnit(context: Context) {
    private val app = context.applicationContext
    private var toolkit: ServiceConnection? = null
    private var btModule: RemoteModule? = null
    private val btLog = BtUpdateLog { EventLog.add("CarLink", it) }
    private val btWatch = object : ModuleCallback.Stub() {
        override fun update(updateCode: Int, ints: IntArray?, floats: FloatArray?, strings: Array<String>?) =
            btLog.update(updateCode, ints)
    }

    fun engaged(engine: Engine?) {
        if (engine != null) start(engine) else stop()
    }

    private fun start(engine: Engine) {
        runCatching { app.startService(Intent(STOCK_DISCONNECT).setPackage(STOCK_APP)) }
        floatingButton(show = false)
        if (toolkit != null) return
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val ok = runCatching { mainCmd(binder, CMD_APP_ID, APP_ID_THIRD_PARTY_PLAYER) }
                    .onFailure { Log.w(TAG, "toolkit cmd failed", it) }.isSuccess
                EventLog.add("CarLink", "FYT: ${engine.name} set as the audio source (APPID 10): $ok")
                watchBluetooth(binder)
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val bound = runCatching {
            app.bindService(Intent().setClassName(MS_PACKAGE, MS_TOOLKIT), connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (bound) toolkit = connection else runCatching { app.unbindService(connection) }
    }

    /** Logs whether the stereo's own Bluetooth saw a call or plays music while a session runs (#126). */
    private fun watchBluetooth(binder: IBinder) {
        btLog.reset()
        runCatching {
            val module = RemoteToolkit.Stub.asInterface(binder).getRemoteModule(MODULE_BT) ?: error("no Bluetooth module")
            BT_WATCHED.forEach { module.register(btWatch, it, 1) }
            btModule = module
        }.onFailure { Log.w(TAG, "Bluetooth module register failed", it) }
    }

    private fun stop() {
        floatingButton(show = true)
        btModule?.let { module -> BT_WATCHED.forEach { runCatching { module.unregister(btWatch, it) } } }
        btModule = null
        toolkit?.let { runCatching { app.unbindService(it) } }
        toolkit = null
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
        private const val APP_ID_THIRD_PARTY_PLAYER = 10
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
 * Module 2 updates in the log, rate-limited: a value only when it changes, and at most [MAX_LINES] lines per
 * code per session (the play state can flicker).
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
            count < MAX_LINES -> log("FYT: stereo Bluetooth $name (2/$code) = $value")
            count == MAX_LINES -> log("FYT: stereo Bluetooth $name (2/$code) = $value; further changes not logged")
        }
    }

    companion object {
        const val PHONE_STATE = 9
        const val PLAY_STATE = 13
        const val MAX_LINES = 20
        private val NAMES = mapOf(PHONE_STATE to "phone state", PLAY_STATE to "play state")
    }
}
