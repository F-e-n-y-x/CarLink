package com.carlink.core.diagnostics

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.carlink.core.settings.CarLinkPreferences
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One log line at each start of the main process, for "it doesn't start with the car" and "no end recorded"
 * (#126): how long after the stereo turned on CarLink started, whether a wake broadcast has reached it since then
 * (and how long ago: a stereo that sleeps instead of shutting down keeps an earlier drive's),
 * and the last crash. Without it, a stereo that never tells CarLink it started looks the same in the log as one
 * where the driver was quicker, and a session cut short by a crash the same as one closed by the driver. Android
 * 11+ also says why a process ended (the log's summary); Android 10 does not.
 */
object ProcessStartNote {
    private const val PREFS = "carlink_process_start"
    private const val KEY_WAKE_BOOT = "wake_boot"
    private const val KEY_WAKE_ACTION = "wake_action"
    private const val KEY_WAKE_AT = "wake_at"
    /** DiPlay's CrashRecord. */
    private const val CRASH_FILE = "logs/last-crash.txt"

    fun log(context: Context) = EventLog.add("CarLink", line(
        upMillis = SystemClock.elapsedRealtime(),
        startWithCar = CarLinkPreferences(context).startOnBoot,
        wake = prefs(context).takeIf { it.getInt(KEY_WAKE_BOOT, -2) == bootCount(context) }?.getString(KEY_WAKE_ACTION, null),
        wakeAtMillis = prefs(context).getLong(KEY_WAKE_AT, 0),
        crash = runCatching { File(context.filesDir, CRASH_FILE).useLines { it.take(3).toList() } }.getOrDefault(emptyList()),
    ))

    /** A boot or ignition broadcast reached CarLink. */
    fun onWake(context: Context, action: String?) {
        prefs(context).edit().putInt(KEY_WAKE_BOOT, bootCount(context)).putString(KEY_WAKE_ACTION, action)
            .putLong(KEY_WAKE_AT, SystemClock.elapsedRealtime()).apply()
    }

    /** [crash]: the record's first lines (`crash atEpochMs=… thread=…`, the exception, its first frame). */
    internal fun line(upMillis: Long, startWithCar: Boolean, wake: String?, crash: List<String>, wakeAtMillis: Long = 0): String {
        val at = crash.firstOrNull()?.substringAfter("atEpochMs=", "")?.substringBefore(' ')?.toLongOrNull()
        // The exception's message stays out: it can hold a name. Without a stack the third line can be a cause with its message.
        val frame = crash.getOrNull(2)?.takeIf { it.startsWith("  at ") }
        val crashed = at?.let {
            "${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(it))} " +
                "${crash.getOrNull(1)?.substringBefore(':')?.trim()} ${frame?.trim().orEmpty()}".trim()
        }
        return "CarLink started ${upMillis / 1000} s after the stereo turned on; start with the car ${if (startWithCar) "on" else "off"}; " +
            "wake broadcast since then: ${wake?.let { "$it, ${(upMillis - wakeAtMillis) / 1000} s ago" } ?: "none yet"}; last crash: ${crashed ?: "none recorded"}"
    }

    private fun bootCount(context: Context): Int =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT) }.getOrDefault(-1)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
