package com.shilapi.xcertplay.transport

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.Build

internal object UsbPermissionBroadcast {
    /** Signature permission declared in the manifest. Only this app can hold it. */
    fun senderPermission(context: Context): String = "${context.packageName}.USB_PERMISSION_RESULT"

    /**
     * Android 13 adds RECEIVER_NOT_EXPORTED. Before that a receiver registered at run time accepts broadcasts from
     * any app, so require a permission that only this app holds. The USB dialog result is sent through this
     * app's own PendingIntent, so it carries this app's identity.
     */
    fun register(context: Context, receiver: BroadcastReceiver, filter: IntentFilter) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter, senderPermission(context), null)
        }
    }

    /**
     * CarLink: the USB permission result PendingIntent must be mutable. The system adds EXTRA_DEVICE and
     * EXTRA_PERMISSION_GRANTED to it; an immutable one arrives without them, the receiver drops the result and
     * the engine waits forever (Galaxy Tab S9, Android 16, target 37).
     */
    fun pendingIntentFlags(sdk: Int): Int =
        PendingIntent.FLAG_UPDATE_CURRENT or if (sdk >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

    /**
     * CarLink: Samsung's `hasPermission` returns false for an iPhone the system just granted (Tab S9, One UI 8,
     * Knox ApplicationPolicy), so a successful `openDevice` counts as permission too. [probeOpen] runs only
     * when `hasPermission` said no.
     */
    fun canOpen(hasPermission: Boolean, probeOpen: () -> Boolean): Boolean = hasPermission || probeOpen()

    /**
     * CarLink: a failed probe `openDevice` throws a SecurityException that Android logs with a stack, so the polls
     * (every 100 to 500 ms) must not probe each time: at most once a second, unless [force] (one per grant or broadcast).
     */
    fun shouldProbe(nowMs: Long, lastProbeMs: Long, force: Boolean): Boolean = force || nowMs - lastProbeMs >= PROBE_MIN_INTERVAL_MS

    const val PROBE_MIN_INTERVAL_MS = 1_000L
}
