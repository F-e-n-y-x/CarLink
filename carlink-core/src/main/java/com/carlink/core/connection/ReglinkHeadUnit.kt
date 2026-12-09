package com.carlink.core.connection

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import com.carlink.core.connection.aa.AaProtocol
import com.carlink.core.core.Engine
import com.carlink.core.diagnostics.EventLog
import com.shilapi.xcertplay.CarPlayHostIntegration
import com.shilapi.xcertplay.airplay.CarPlayMediaButton

/**
 * A Reglink head unit (`com.reglink.services`; MTK6580, CMENZX80-U1, …) sends its steering-wheel
 * and panel buttons as proprietary Reglink key codes, not as Android key events. `reglink_services`
 * exposes an exported `DroidCarService` (no permission) whose `Key` service takes background key
 * clients; the stock CarPlay/AA glue in `reglink3rdsdkhost` is one such client.
 *
 * [ReglinkHeadUnit] registers as one only while CarLink has a projection session, translates the
 * projection-relevant codes to the standard keys each engine already handles, and consumes exactly
 * those. Volume, power, source, radio/navigation and the stereo's own app keys return false, so the
 * head unit keeps its normal behaviour.
 */
internal class ReglinkHeadUnit private constructor(private val app: Context) {
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var engine: Engine? = null
    private var connection: ServiceConnection? = null
    private var keyService: IBinder? = null
    private var keyClient: IBinder? = null
    private var callback: Binder? = null

    /** The pending single Mode press, cancelled by a second press inside the double-press window. */
    private var pendingModeTap: Runnable? = null
    private var lastModeTapAt = 0L

    /** The Next/Previous seek currently held on the engine, released on key-up or session end. */
    @Volatile private var heldSeek: HeldSeek? = null

    /** No session: unregister and unbind. With a session: bind if not already bound. */
    fun engaged(engine: Engine?) {
        this.engine = engine
        if (engine == null) {
            cancelModeTap()
            disconnect()
        } else {
            connect()
        }
    }

    private fun connect() {
        if (engine == null || connection != null) return
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder) = attach(service)
            override fun onServiceDisconnected(name: ComponentName?) = lost("disconnected")
            override fun onBindingDied(name: ComponentName?) = lost("binding died")
            override fun onNullBinding(name: ComponentName?) = lost("null binding")
        }
        connection = conn
        val bound = runCatching {
            app.bindService(Intent(ACTION).setPackage(PACKAGE), conn, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) {
            connection = null
            note("bind failed")
        }
    }

    private fun attach(service: IBinder) {
        if (engine == null) { disconnect(); return }
        val key = runCatching { service.getService(BINDER_KEY) }.getOrNull()
        if (key == null) {
            note("no Key binder")
            return
        }
        val cb = KeyCallback()
        val client = runCatching { key.register(cb) }.getOrNull()
        if (client == null) {
            note("Key callback refused")
            return
        }
        keyService = key
        keyClient = client
        callback = cb
        runCatching { key.linkToDeath(deathRecipient, 0) }
        runCatching { client.setId(CLIENT_ID) }
        runCatching { client.enableBackground(true) }
        note("key client registered")
    }

    private fun lost(why: String) {
        if (connection == null) return
        releaseHeldSeek()
        note(why)
        keyService = null
        keyClient = null
        callback = null
        val conn = connection
        connection = null
        if (conn != null) runCatching { app.unbindService(conn) }
        if (engine != null) main.postDelayed({ connect() }, RECONNECT_MILLIS)
    }

    private fun disconnect() {
        releaseHeldSeek()
        val key = keyService
        val cb = callback
        if (key != null && cb != null) runCatching { key.unregister(cb) }
        if (key != null) runCatching { key.unlinkToDeath(deathRecipient, 0) }
        keyService = null
        keyClient = null
        callback = null
        val conn = connection
        connection = null
        if (conn != null) runCatching { app.unbindService(conn) }
    }

    private val deathRecipient = IBinder.DeathRecipient {
        main.post {
            releaseHeldSeek()
            note("service died")
            keyService = null
            keyClient = null
            callback = null
            if (engine != null) {
                val conn = connection
                connection = null
                if (conn != null) runCatching { app.unbindService(conn) }
                main.postDelayed({ connect() }, RECONNECT_MILLIS)
            }
        }
    }

    private inner class KeyCallback : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != TRANSACTION_KEY_CALLBACK) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(CALLBACK_DESCRIPTOR)
            val event = readEvent(data)
            val handled = event != null && onKey(event)
            if (reply != null) {
                reply.writeNoException()
                reply.writeInt(if (handled) 1 else 0)
            }
            return true
        }
    }

    /** Reads `com.reglink.parcel.KeyEvent.writeToParcel()`; null for an empty event. */
    private fun readEvent(data: Parcel): ReglinkEvent? {
        if (data.readInt() == 0) return null
        val code = data.readInt()
        val action = data.readByte().toInt() and 0xFF
        data.readLong() // timestamp
        data.readInt() // handleCount
        data.readByte() // from
        val holdTime = data.readInt()
        data.readInt() // modelKey
        data.readString() // stringKey
        return ReglinkEvent(code, action, holdTime)
    }

    /**
     * Called on the Binder thread. Decide and answer at once; the engine work is posted to the main
     * thread. A Next/Previous hold becomes an engine seek; other long presses are left to the head unit.
     */
    private fun onKey(event: ReglinkEvent): Boolean {
        val action = ReglinkKeys.action(event.code) ?: return false
        val engine = engine ?: return false
        // Mode is CarLink's own only where the host can handle it; otherwise the stereo's
        // modeSwitch must keep it.
        if (action == ReglinkKeyAction.MODE &&
            !runCatching { CarLinkCore.config.host.canHandleModeKey(app) }.getOrDefault(false)) {
            return false
        }
        val shortPress = event.holdTime == 0
        when (event.action) {
            ACTION_DOWN -> {
                // Next/Previous wait for the release: a tap becomes one click, a hold becomes a seek.
                if (action == ReglinkKeyAction.PREVIOUS || action == ReglinkKeyAction.NEXT) return true
                // Android Auto keys are an explicit down/up pair; CarPlay takes one HID press.
                if (engine == Engine.ANDROID_AUTO && action.forEngineKey()) main.post { sendAap(action, down = true) }
                return true
            }
            ACTION_UP -> {
                val seek = heldSeek
                if (seek != null && seek.action == action) {
                    heldSeek = null
                    main.post { stopSeek(seek) }
                    return true
                }
                if ((action == ReglinkKeyAction.PREVIOUS || action == ReglinkKeyAction.NEXT) &&
                    engine == Engine.ANDROID_AUTO) {
                    main.post {
                        sendAap(action, down = true)
                        sendAap(action, down = false)
                    }
                    return true
                }
                if (action == ReglinkKeyAction.MODE && shortPress) main.post { onModeTap() }
                else main.post { deliver(engine, action, shortPress) }
                return true
            }
            ACTION_HOLD -> {
                if (action == ReglinkKeyAction.PREVIOUS || action == ReglinkKeyAction.NEXT) {
                    if (event.holdTime >= SEEK_HOLD_MILLIS && heldSeek == null) {
                        val seek = HeldSeek(engine, action)
                        heldSeek = seek
                        main.post { startSeek(seek) }
                    }
                    return true // the stereo's own MediaHub fast-forward command is replaced by ours
                }
                // A hold is not the first half of a double press: let the stereo's own long press
                // (mute) run and drop any pending single source cycle.
                if (action == ReglinkKeyAction.MODE) main.post { cancelModeTap(); lastModeTapAt = 0L }
                return false
            }
            else -> return false
        }
    }

    /** Presses Fast Forward/Rewind on the active engine for a Next/Previous long press. */
    private fun startSeek(seek: HeldSeek) {
        if (heldSeek !== seek) return // released before this posted press ran
        when (seek.engine) {
            Engine.CARPLAY -> {
                val index = if (seek.action == ReglinkKeyAction.NEXT) CarPlayMediaButton.FAST_FORWARD else CarPlayMediaButton.REWIND
                if (!CarPlayHostIntegration.holdMediaButton(index)) note("CarPlay seek not sent")
            }
            Engine.ANDROID_AUTO -> sendAapKey(seekKeyCode(seek.action), down = true)
        }
    }

    /** Releases the key [startSeek] pressed. */
    private fun stopSeek(seek: HeldSeek) {
        when (seek.engine) {
            Engine.CARPLAY -> if (!CarPlayHostIntegration.releaseMediaButton()) note("CarPlay seek release not sent")
            Engine.ANDROID_AUTO -> sendAapKey(seekKeyCode(seek.action), down = false)
        }
    }

    private fun releaseHeldSeek() {
        val seek = heldSeek ?: return
        heldSeek = null
        stopSeek(seek)
    }

    private fun seekKeyCode(action: ReglinkKeyAction): Int =
        if (action == ReglinkKeyAction.NEXT) KeyEvent.KEYCODE_MEDIA_FAST_FORWARD else KeyEvent.KEYCODE_MEDIA_REWIND

    /**
     * One short Mode press runs the source cycle; a second inside [DOUBLE_PRESS_MILLIS] cancels
     * that and toggles the floating button instead. Runs on the main thread.
     */
    private fun onModeTap() {
        val now = SystemClock.uptimeMillis()
        if (now - lastModeTapAt <= DOUBLE_PRESS_MILLIS) {
            cancelModeTap()
            lastModeTapAt = 0L
            runCatching { CarLinkCore.config.host.onFloatingSwitcherToggle(app) }
            return
        }
        lastModeTapAt = now
        val single = Runnable {
            pendingModeTap = null
            lastModeTapAt = 0L
            runCatching { CarLinkCore.config.host.onModeKey(app) }
        }
        pendingModeTap = single
        main.postDelayed(single, DOUBLE_PRESS_MILLIS)
    }

    private fun cancelModeTap() {
        pendingModeTap?.let { main.removeCallbacks(it) }
        pendingModeTap = null
    }

    private fun deliver(engine: Engine, action: ReglinkKeyAction, shortPress: Boolean) {
        if (action == ReglinkKeyAction.MODE) return
        when (action) {
            ReglinkKeyAction.VOICE -> {
                if (!shortPress) return
                if (engine == Engine.CARPLAY) {
                    if (!CarPlayHostIntegration.requestSiri()) note("Siri not sent")
                } else {
                    app.sendBroadcast(Intent(AaProtocol.ACTION_COMMAND).setPackage(app.packageName)
                        .putExtra(AaProtocol.EXTRA_COMMAND, AaProtocol.COMMAND_VOICE))
                }
                return
            }
            else -> Unit
        }
        if (engine == Engine.CARPLAY) {
            if (!shortPress) return
            val sent = when (action) {
                ReglinkKeyAction.PREVIOUS -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.PREVIOUS)
                ReglinkKeyAction.NEXT -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.NEXT)
                ReglinkKeyAction.PLAY_PAUSE -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.PLAY_PAUSE)
                ReglinkKeyAction.PLAY -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.PLAY)
                ReglinkKeyAction.PAUSE -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.PAUSE)
                ReglinkKeyAction.ANSWER -> CarPlayHostIntegration.answerCall()
                ReglinkKeyAction.HANG_UP -> CarPlayHostIntegration.endCall()
                ReglinkKeyAction.VOICE, ReglinkKeyAction.MODE -> false
            }
            if (!sent) note("$action not sent to CarPlay")
        } else {
            sendAap(action, down = false)
        }
    }

    private fun sendAap(action: ReglinkKeyAction, down: Boolean) {
        val keyCode = ReglinkKeys.androidKeyCode(action) ?: return
        sendAapKey(keyCode, down)
    }

    private fun sendAapKey(keyCode: Int, down: Boolean) {
        app.sendBroadcast(Intent(AaProtocol.ACTION_COMMAND).setPackage(app.packageName)
            .putExtra(AaProtocol.EXTRA_COMMAND, AaProtocol.COMMAND_KEY)
            .putExtra(AaProtocol.EXTRA_KEY_CODE, keyCode)
            .putExtra(AaProtocol.EXTRA_KEY_DOWN, down))
    }

    private fun ReglinkKeyAction.forEngineKey(): Boolean = ReglinkKeys.androidKeyCode(this) != null

    private fun note(message: String) {
        Log.i(TAG, message)
        EventLog.add("CarLink", "Reglink SWC: $message")
    }

    private data class ReglinkEvent(val code: Int, val action: Int, val holdTime: Int)

    private data class HeldSeek(val engine: Engine, val action: ReglinkKeyAction)

    companion object {
        private const val TAG = "CarLink-Reglink"
        private const val PACKAGE = "com.reglink.services"
        private const val ACTION = "com.reglink.action.DroidCarService"
        private const val CLIENT_ID = "carlink"
        private const val RECONNECT_MILLIS = 1_000L
        // Longer than KeyService's first hold event (400 ms) but shorter than its 600 ms long-press
        // action, so a hold cancels the single source cycle before the stereo's mute fires.
        private const val DOUBLE_PRESS_MILLIS = 500L
        private const val SEEK_HOLD_MILLIS = 600L

        private const val ACTION_DOWN = 1
        private const val ACTION_UP = 3
        private const val ACTION_HOLD = 5

        private const val BINDER_KEY = "Key"
        private const val DROID_DESCRIPTOR = "com.reglink.services.IDroidService"
        private const val KEY_DESCRIPTOR = "com.reglink.services.IKeyService"
        private const val CLIENT_DESCRIPTOR = "com.reglink.services.IKeyClient"
        private const val CALLBACK_DESCRIPTOR = "com.reglink.services.IKeyCallback"

        private const val TRANSACTION_GET_SERVICE = 2
        private const val TRANSACTION_REGISTER = 5
        private const val TRANSACTION_UNREGISTER = 6
        private const val TRANSACTION_SET_ID = 1
        private const val TRANSACTION_ENABLE_BACKGROUND = 4
        private const val TRANSACTION_KEY_CALLBACK = 1

        /**
         * A Reglink head unit: `com.reglink.services` is installed as a system app (or its system
         * update). A user-installed package with that name on a tablet is not enough.
         */
        fun present(context: Context): Boolean = runCatching {
            val info = context.packageManager.getApplicationInfo(PACKAGE, 0)
            info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        }.getOrDefault(false)

        fun createIfPresent(context: Context): ReglinkHeadUnit? =
            if (present(context)) ReglinkHeadUnit(context.applicationContext) else null

        private fun IBinder.getService(name: String): IBinder? = transactCall(DROID_DESCRIPTOR, TRANSACTION_GET_SERVICE) {
            writeString(name)
        }?.let { reply ->
            try {
                reply.readStrongBinder()
            } finally {
                reply.recycle()
            }
        }

        private fun IBinder.register(callback: IBinder): IBinder? =
            transactCall(KEY_DESCRIPTOR, TRANSACTION_REGISTER) { writeStrongBinder(callback) }?.let { reply ->
                try {
                    reply.readStrongBinder()
                } finally {
                    reply.recycle()
                }
            }

        private fun IBinder.unregister(callback: IBinder) {
            transactCall(KEY_DESCRIPTOR, TRANSACTION_UNREGISTER) { writeStrongBinder(callback) }?.recycle()
        }

        private fun IBinder.setId(id: String) {
            transactCall(CLIENT_DESCRIPTOR, TRANSACTION_SET_ID) { writeString(id) }?.recycle()
        }

        private fun IBinder.enableBackground(enabled: Boolean) {
            transactCall(CLIENT_DESCRIPTOR, TRANSACTION_ENABLE_BACKGROUND) {
                writeInt(if (enabled) 1 else 0)
            }?.recycle()
        }

        /**
         * One synchronous call in the interface's own proxy layout. The returned reply still carries
         * the caller's data (a binder or an int); the caller recycles it.
         */
        private inline fun IBinder.transactCall(
            descriptor: String,
            code: Int,
            write: Parcel.() -> Unit,
        ): Parcel? {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(descriptor)
                data.write()
                if (!transact(code, data, reply, 0)) {
                    reply.recycle()
                    null
                } else {
                    reply.readException()
                    reply
                }
            } catch (e: Exception) {
                Log.w(TAG, "Reglink $descriptor/$code failed: ${e.javaClass.simpleName}", e)
                reply.recycle()
                null
            } finally {
                data.recycle()
            }
        }
    }
}
