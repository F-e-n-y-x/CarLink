package com.carlink.core.connection

import android.content.Context
import android.content.Intent
import android.util.Log
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.settings.CarLinkPreferences

/**
 * The stereo's own zLink (com.zjinnova.zlink) is often a persistent system app whose app info
 * cannot disable it. When a phone is plugged in, its daemon switches the USB port to device mode
 * and the iPhone disappears about 3 s later (likely #97). zLink obeys the firmware's own command
 * broadcast: `ACTION_EXIT` stops its connect daemon and keeps a suspend flag across restarts,
 * `ACTION_ENTER` clears it (re-headunit-apps joying-qcm6125.md §CarService → ZLink). Nothing of
 * zLink's data is touched. From the j0hann3sk/CarLink-ZLINK_fix fork.
 */
object ZLinkPause {
    private const val TAG = "CarLink-ZLink"
    const val PACKAGE = "com.zjinnova.zlink"
    const val EXIT = "ACTION_EXIT"
    const val ENTER = "ACTION_ENTER"

    /** zLink is installed and enabled (a disabled zLink has nothing to pause). */
    fun installed(context: Context): Boolean =
        runCatching { context.packageManager.getApplicationInfo(PACKAGE, 0).enabled }.getOrDefault(false)

    fun paused(context: Context): Boolean = CarLinkPreferences(context).pauseZLink

    /** The driver's choice: pauses zLink now, or gives it its connections back. */
    fun setPaused(context: Context, paused: Boolean) {
        CarLinkPreferences(context).pauseZLink = paused
        send(context, if (paused) EXIT else ENTER)
    }

    /** At app start and when a phone is plugged in: pauses zLink again, in case the firmware restarted it. */
    fun reassert(context: Context) {
        if (paused(context)) send(context, EXIT)
    }

    /** zLink's command broadcast, explicit to zLink so no other app hears it. */
    fun command(command: String): Intent = Intent(PACKAGE).setPackage(PACKAGE).putExtra("command", command)

    private fun send(context: Context, command: String) {
        if (!installed(context)) return
        runCatching { context.sendBroadcast(command(command)) }
            .onSuccess { EventLog.add("CarLink", "zLink: $command sent") }
            .onFailure { Log.w(TAG, "zLink $command failed", it) }
    }
}
