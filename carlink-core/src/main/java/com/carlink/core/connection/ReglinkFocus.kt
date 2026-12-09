package com.carlink.core.connection

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import java.util.concurrent.Executors

/**
 * The last non-CarLink screen a Reglink stereo focused. `WindowFocusListener` in
 * `com.reglink.services` writes the focused `package/activity` to the shared variable
 * `navbar.focus_window` and announces it with message 202; the system's own window focus listener
 * fills it, so it sees other apps even though Android only lets a normal app read its own tasks.
 *
 * CarLink keeps the latest non-CarLink component for the Mode source cycle
 * ([CarLinkCore.lastOtherApp]). Reads happen off the Binder thread; failures only mean the cycle
 * falls back to the recent-task search or the stereo's own Home.
 */
internal object ReglinkFocus {
    private const val TAG = "CarLink-ReglinkFocus"
    private const val PACKAGE = "com.reglink.services"
    private const val ACTION = "com.reglink.action.DroidCarService"
    private const val PROVIDER = "content://com.reglink.services.provider.sharedvar"
    private const val FOCUS_KEY = "navbar.focus_window"
    private const val FOCUS_MESSAGE = 202
    private const val BINDER_MESSAGE = "Message"

    private const val DROID_DESCRIPTOR = "com.reglink.services.IDroidService"
    private const val MESSAGE_DESCRIPTOR = "com.reglink.services.IMessageService"
    private const val CLIENT_DESCRIPTOR = "com.reglink.services.IMessageClient"
    private const val CALLBACK_DESCRIPTOR = "com.reglink.services.IMessageCallback"
    private const val TRANSACTION_GET_SERVICE = 2
    private const val TRANSACTION_REGISTER = 3
    private const val TRANSACTION_CLIENT_SET_ID = 1
    private const val TRANSACTION_CLIENT_SUBSCRIBE = 3
    private const val TRANSACTION_CALLBACK = 1

    private val worker = Executors.newSingleThreadExecutor {
        Thread(it, "carlink-reglink-focus").apply { isDaemon = true }
    }

    @Volatile private var lastOther: ComponentName? = null
    @Volatile private var installed = false
    private var connection: ServiceConnection? = null
    private var messageService: IBinder? = null
    private var client: IBinder? = null
    private var callback: Binder? = null

    /** The head unit runs `com.reglink.services`. */
    fun present(context: Context): Boolean = ReglinkHeadUnit.present(context)

    /** The last non-CarLink component, or null off a Reglink unit / before any focus change. */
    fun lastOther(context: Context): ComponentName? = if (present(context)) lastOther else null

    /** Main process, once: follow focus changes for the process's life. */
    fun install(context: Context) {
        val app = context.applicationContext
        if (installed || !present(app)) return
        installed = true
        bind(app)
    }

    private fun bind(app: Context) {
        if (connection != null) return
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder) = attach(app, service)
            override fun onServiceDisconnected(name: ComponentName?) {
                connection = null
                messageService = null
                client = null
                callback = null
            }
        }
        connection = conn
        val bound = runCatching {
            app.bindService(Intent(ACTION).setPackage(PACKAGE), conn, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) {
            connection = null
            Log.w(TAG, "bind failed")
        }
    }

    private fun attach(app: Context, service: IBinder) {
        val messages = runCatching { service.getService(BINDER_MESSAGE) }.getOrNull() ?: run {
            Log.w(TAG, "no Message binder")
            return
        }
        val cb = Callback(app)
        val registered = runCatching { messages.register(cb) }.getOrNull() ?: run {
            Log.w(TAG, "message callback refused")
            return
        }
        messageService = messages
        client = registered
        callback = cb
        runCatching { registered.setId("carlink-focus") }
        runCatching { registered.subscribe(intArrayOf(FOCUS_MESSAGE)) }
        worker.execute { readFocus(app) }
    }

    private fun readFocus(app: Context) {
        val request = Bundle().apply { putInt("value_type", 1) }
        val reply = runCatching {
            app.contentResolver.call(Uri.parse(PROVIDER), "get", FOCUS_KEY, request)
        }.getOrNull() ?: return
        val value = reply.getString("value") ?: return
        val component = runCatching { ComponentName.unflattenFromString(value) }.getOrNull() ?: return
        if (component.packageName.isBlank() || component.packageName == app.packageName) return
        // Only a screen that can be opened again; this filters system-bar/overlay windows.
        val launchable = runCatching {
            app.packageManager.resolveActivity(Intent().setComponent(component), 0) != null
        }.getOrDefault(false)
        if (launchable) lastOther = component
    }

    private class Callback(private val app: Context) : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != TRANSACTION_CALLBACK) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(CALLBACK_DESCRIPTOR)
            if (data.readInt() != 0) {
                val what = data.readInt()
                data.readInt() // paramInt
                val paramString = data.readString()
                data.readBundle(ReglinkFocus::class.java.classLoader)
                data.readInt() // sender
                data.readLong() // when
                if (what == FOCUS_MESSAGE && paramString == FOCUS_KEY) worker.execute { readFocus(app) }
            }
            reply?.writeNoException()
            return true
        }
    }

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
        transactCall(MESSAGE_DESCRIPTOR, TRANSACTION_REGISTER) { writeStrongBinder(callback) }?.let { reply ->
            try {
                reply.readStrongBinder()
            } finally {
                reply.recycle()
            }
        }

    private fun IBinder.setId(id: String) {
        transactCall(CLIENT_DESCRIPTOR, TRANSACTION_CLIENT_SET_ID) { writeString(id) }?.recycle()
    }

    private fun IBinder.subscribe(messages: IntArray) {
        transactCall(CLIENT_DESCRIPTOR, TRANSACTION_CLIENT_SUBSCRIBE) { writeIntArray(messages) }?.recycle()
    }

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
