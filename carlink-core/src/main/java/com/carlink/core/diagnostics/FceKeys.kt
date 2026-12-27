package com.carlink.core.diagnostics

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.view.KeyEvent

/**
 * Listens to the FCE firmware's key service while a projection is connected and logs each key it
 * hands out, as [EventLog] lines tagged "Keys". The listener itself only reads: each key is passed
 * to [onKey], where [com.carlink.core.connection.FceWheelKeys] decides whether CarLink sends it on.
 *
 * Why: on a CS75 Plus 2023 the wheel keys never reach Android as KeyEvents or broadcasts. The car's
 * own apps get them by registering an `IMiscInputListener` with `fce_misc_service_input`
 * (`com.fce.misc.proxy.input.IMiscInput`: registerListener=1, unregisterListener=2; the listener's
 * onKeyEvent(KeyEvent, int)=2, read from the car's own app). If the keys arrive here,
 * CarLink can later send Next and Previous to the phone through CarPlay or Android Auto.
 */
object FceKeys {
    const val TAG = "Keys"
    const val SERVICE = "fce_misc_service_input"
    const val INPUT = "com.fce.misc.proxy.input.IMiscInput"
    const val LISTENER = "com.fce.misc.proxy.input.IMiscInputListener"
    const val REGISTER = IBinder.FIRST_CALL_TRANSACTION // 1
    const val UNREGISTER = IBinder.FIRST_CALL_TRANSACTION + 1 // 2
    const val ON_KEY_EVENT = IBinder.FIRST_CALL_TRANSACTION + 1 // 2

    /** The wheel's keys by name, so a line reads the same wherever Android's own name table is missing. */
    private val KNOWN = mapOf(
        KeyEvent.KEYCODE_MEDIA_NEXT to "KEYCODE_MEDIA_NEXT",
        KeyEvent.KEYCODE_MEDIA_PREVIOUS to "KEYCODE_MEDIA_PREVIOUS",
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to "KEYCODE_MEDIA_PLAY_PAUSE",
        KeyEvent.KEYCODE_MEDIA_PLAY to "KEYCODE_MEDIA_PLAY",
        KeyEvent.KEYCODE_MEDIA_PAUSE to "KEYCODE_MEDIA_PAUSE",
        KeyEvent.KEYCODE_MEDIA_STOP to "KEYCODE_MEDIA_STOP",
        KeyEvent.KEYCODE_VOLUME_UP to "KEYCODE_VOLUME_UP",
        KeyEvent.KEYCODE_VOLUME_DOWN to "KEYCODE_VOLUME_DOWN",
        KeyEvent.KEYCODE_VOLUME_MUTE to "KEYCODE_VOLUME_MUTE",
        KeyEvent.KEYCODE_VOICE_ASSIST to "KEYCODE_VOICE_ASSIST",
        KeyEvent.KEYCODE_CALL to "KEYCODE_CALL",
        KeyEvent.KEYCODE_ENDCALL to "KEYCODE_ENDCALL",
        KeyEvent.KEYCODE_HEADSETHOOK to "KEYCODE_HEADSETHOOK",
    )

    /** "fce key KEYCODE_MEDIA_NEXT down repeat=0 arg=1" */
    fun describe(keyCode: Int, action: Int, repeat: Int, arg: Int): String {
        val name = KNOWN[keyCode] ?: runCatching { KeyEvent.keyCodeToString(keyCode) }.getOrNull() ?: "key$keyCode"
        val what = when (action) {
            KeyEvent.ACTION_DOWN -> "down"
            KeyEvent.ACTION_UP -> "up"
            else -> "action$action"
        }
        return "fce key $name $what repeat=$repeat arg=$arg"
    }

    /** Each key the car hands out, after it is logged; called on a binder thread. */
    @Volatile var onKey: ((KeyEvent) -> Unit)? = null

    /** onKeyEvent's arguments after the interface token: an AIDL "in KeyEvent" (a presence flag, then the event) and an int. */
    fun readEvent(data: Parcel): Pair<KeyEvent?, Int> {
        val event = if (data.readInt() != 0) KeyEvent.CREATOR.createFromParcel(data) else null
        return event to data.readInt()
    }

    fun readKey(data: Parcel): String = line(readEvent(data))

    private fun line(read: Pair<KeyEvent?, Int>): String {
        val (event, arg) = read
        return if (event == null) "fce key none arg=$arg" else describe(event.keyCode, event.action, event.repeatCount, arg)
    }

    private class Listener : Binder() {
        init { attachInterface(null, LISTENER) }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) return super.onTransact(code, data, reply, flags)
            var event: KeyEvent? = null
            val text = runCatching {
                data.enforceInterface(LISTENER)
                if (code == ON_KEY_EVENT) readEvent(data).also { event = it.first }.let { line(it) }
                else "fce key call code=$code bytes=${data.dataSize()}"
            }.getOrElse { "fce key unreadable code=$code ${it.javaClass.simpleName}" }
            EventLog.add(TAG, text)
            if (flags and FLAG_ONEWAY == 0) reply?.writeNoException()
            event?.let { e -> runCatching { onKey?.invoke(e) } }
            return true
        }
    }

    private const val OK = "ok"
    private val lock = Any()
    private var service: IBinder? = null
    private var listener: Listener? = null

    /** The car's key service, null when it has none; a fake in tests. */
    @Volatile internal var findService: () -> IBinder? = ::carKeyService

    internal fun carKeyService(): IBinder? = Class.forName("android.os.ServiceManager")
        .getMethod("getService", String::class.java).invoke(null, SERVICE) as? IBinder

    /**
     * A projection connected: register. [what] names it in the log line. True only when the service took
     * the listener: without it no key arrives here, and another source of the same keys must stay on.
     */
    fun start(what: String): Boolean = runCatching {
        synchronized(lock) {
            stopLocked()
            val binder = findService()
            if (binder == null) {
                EventLog.add(TAG, "$what: this car has no key service")
                return@synchronized false
            }
            val l = Listener()
            val result = call(binder, REGISTER, l)
            EventLog.add(TAG, "$what: listening to the car's key service $result")
            if (result != OK) return@synchronized false
            service = binder
            listener = l
            true
        }
    }.getOrElse {
        EventLog.add(TAG, "$what: car key service not reachable ${it.javaClass.simpleName}")
        false
    }

    /** The projection left Connected. */
    fun stop() {
        runCatching { synchronized(lock) { stopLocked() } }
    }

    private fun stopLocked() {
        val binder = service
        val l = listener
        service = null
        listener = null
        if (binder != null && l != null) runCatching { call(binder, UNREGISTER, l) }
    }

    /** One registerListener/unregisterListener call; "ok" or the exception the service answered with. */
    private fun call(binder: IBinder, code: Int, l: IBinder): String {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(INPUT)
            data.writeStrongBinder(l)
            // False: the service does not know the call, and the empty reply holds no exception to say so.
            if (!binder.transact(code, data, reply, 0)) return "refused: unknown call"
            runCatching { reply.readException(); OK }.getOrElse { "refused ${it.javaClass.simpleName}: ${it.message}" }
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
