package com.carlink.core.connection

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.settings.WirelessPath

/**
 * Stops Automatic choosing Wi-Fi Direct on a stereo whose own firmware dies of it.
 *
 * An Alps MT8163 unit (tb8163p3_bsp, Android 9) took its whole system down about 20 s into every
 * wireless Android Auto session: its WifiP2pService threw a NullPointerException in
 * `GroupCreatedState.processMessage` (writing `WifiP2pDevice.interfaceAddress` on a null device),
 * which runs inside system_server, so Android restarted under CarLink. CarLink's own logs ended
 * mid-session with no error; only the stereo's bug report showed it (2026-12-02). The car hotspot
 * worked on the same unit.
 *
 * How it is seen without system logs: every app process is a child of zygote, and zygote restarts
 * with system_server. A Wi-Fi Direct attempt leaves a marker when it starts (zygote's pid, the time
 * since boot, the kernel's boot id): on that unit the system mostly died while the phone was still
 * joining, 14 to 45 s after the start and before any picture, so a marker left only by a connected
 * session missed four restarts out of five (2026-12-03). The next start of the main process finds
 * the marker. Zygote's pid changed, the kernel is the same boot and the marker was recent: the system
 * died under the attempt. A real reboot (the car switched off and on) has another boot id. Android's
 * boot count cannot tell the two apart: it also grows when only the system restarts (138 -> 139 on
 * that unit), which made the first version of this guard count nothing.
 *
 * [STRIKES] of those within [STRIKE_WINDOW_MILLIS] block Wi-Fi Direct for
 * Automatic ([WifiDirectSupport.supported]) on this firmware, for both engines: the crash is in the
 * system's Wi-Fi Direct service, not in Android Auto. A driver who picks Wi-Fi Direct still gets it,
 * but each counted restart pauses automatic starts, so the stereo does not walk straight into the
 * next one before the driver can read Home's dialog. A firmware update (another build fingerprint),
 * a Wi-Fi Direct session that stayed up for [PROVEN_MILLIS] or Diagnostics' "Try Wi-Fi Direct again"
 * ([tryAgain]) lifts the block.
 *
 * One restart proves little (some units restart their framework when the ignition comes back), so a
 * single strike only shows a toast. Home's dialog ([noticePending]) waits for the block, or for a
 * driver who chose Wi-Fi Direct by hand, where nothing else would stop the loop. A marker that is
 * found but not counted is logged with the reason, so a false or a missed strike shows in a log.
 */
object WifiDirectCrashGuard {
    const val STRIKES = 2
    const val STRIKE_WINDOW_MILLIS = 24 * 60 * 60 * 1000L
    /** How soon after the attempt started the restart must come to count; the unit was back 14 to 60 s after it. */
    const val RECENT_MILLIS = 3 * 60 * 1000L
    /** A Wi-Fi Direct session that lasted this long shows the firmware copes. */
    const val PROVEN_MILLIS = 5 * 60 * 1000L

    private const val PREFS = "carlink_wifi_direct_crash"
    private const val KEY_ZYGOTE = "marker_zygote"
    private const val KEY_ELAPSED = "marker_elapsed"
    private const val KEY_BOOT_ID = "marker_boot_id"
    private const val KEY_BOOT_WALL = "marker_boot_wall"
    private const val KEY_CONNECTED = "marker_connected_elapsed"
    /** Two starts of one boot agree on when the stereo booted (wall clock minus time since boot) within this. */
    private const val SAME_BOOT_SLACK_MILLIS = 60_000L
    private const val KEY_STRIKES = "strikes"
    private const val KEY_BLOCKED_BUILD = "blocked_build"
    private const val KEY_BLOCKED_SINCE = "blocked_since"
    private const val KEY_NOTICE = "notice_pending"

    /**
     * What a Wi-Fi Direct attempt left behind. [bootId] is the kernel's id of this boot (null where it
     * cannot be read); [bootWallMillis] the wall-clock time the stereo booted, the fallback (-1 unknown).
     */
    data class Marker(val zygotePid: Int, val elapsedMillis: Long, val bootId: String? = null, val bootWallMillis: Long = -1)

    /** True when the system died under the attempt that left [marker]: see the class comment. */
    fun systemDied(marker: Marker, now: Marker): Boolean = whyNotCounted(marker, now) == null

    /** Why [marker] is not a strike, in words for the log; null when the system died under its attempt. [now]: this start. */
    fun whyNotCounted(marker: Marker, now: Marker): String? = when {
        now.zygotePid <= 0 || marker.zygotePid <= 0 -> "the system's process id is unknown"
        now.zygotePid == marker.zygotePid -> "the system kept running (same zygote ${now.zygotePid}): only CarLink restarted"
        // A real reboot (the car switched off and on) also restarts zygote: the kernel's boot id tells them apart.
        marker.bootId != null && now.bootId != null && marker.bootId != now.bootId -> "the stereo rebooted (a new boot id)"
        now.elapsedMillis < marker.elapsedMillis -> "the stereo rebooted (the time since boot went back)"
        (marker.bootId == null || now.bootId == null) && marker.bootWallMillis > 0 && now.bootWallMillis > 0 &&
            kotlin.math.abs(now.bootWallMillis - marker.bootWallMillis) > SAME_BOOT_SLACK_MILLIS -> "the stereo rebooted (it booted at another time)"
        now.elapsedMillis - marker.elapsedMillis > RECENT_MILLIS ->
            "the restart came ${(now.elapsedMillis - marker.elapsedMillis) / 1000} s after the Wi-Fi Direct attempt started (it counts within ${RECENT_MILLIS / 1000} s)"
        else -> null
    }

    /** Pure rule, for tests: Home's dialog only once Automatic skips Wi-Fi Direct, or when the driver chose it by hand. */
    fun raisesNotice(blocked: Boolean, chosenByHand: Boolean): Boolean = blocked || chosenByHand

    /** The strike times kept after adding [now]: only those inside the window. */
    fun strikesAfter(previous: List<Long>, now: Long): List<Long> =
        (previous + now).filter { now - it in 0..STRIKE_WINDOW_MILLIS }.takeLast(STRIKES)

    /**
     * True after the system died under a Wi-Fi Direct session, until the driver answers Home's
     * "Wi-Fi Direct restarted this stereo" dialog (which offers the car hotspot) or Wi-Fi Direct proves itself.
     */
    fun noticePending(context: Context): Boolean = prefs(context).getBoolean(KEY_NOTICE, false)

    /** The driver answered the dialog: it does not come back until the next restart under Wi-Fi Direct. */
    fun dismissNotice(context: Context) = prefs(context).edit().remove(KEY_NOTICE).apply()

    /** True when Automatic must skip Wi-Fi Direct on this firmware. */
    fun blocks(context: Context): Boolean = prefs(context).getString(KEY_BLOCKED_BUILD, null) == Build.FINGERPRINT

    /** When Automatic stopped using Wi-Fi Direct here (wall clock), for Diagnostics; null while it is not blocked. */
    fun blockedSince(context: Context): Long? =
        if (blocks(context)) prefs(context).getLong(KEY_BLOCKED_SINCE, 0L) else null

    /** Diagnostics' "Try Wi-Fi Direct again": Automatic may use it; two more restarts block it again. */
    fun tryAgain(context: Context) {
        prefs(context).edit().remove(KEY_BLOCKED_BUILD).remove(KEY_BLOCKED_SINCE).remove(KEY_STRIKES).remove(KEY_NOTICE).apply()
        EventLog.add("CarLink", "Wi-Fi Direct: the driver asked to try it again; Automatic may use it")
    }

    /** A Wi-Fi Direct attempt starts: leave the marker (the system may die before anything connects). */
    fun started(context: Context) {
        val m = here()
        prefs(context).edit().putInt(KEY_ZYGOTE, m.zygotePid).putLong(KEY_ELAPSED, m.elapsedMillis)
            .putString(KEY_BOOT_ID, m.bootId).putLong(KEY_BOOT_WALL, m.bootWallMillis).remove(KEY_CONNECTED).apply()
    }

    /**
     * An attempt starts on [path] (null: USB). Wi-Fi Direct leaves the marker; any other path ends the
     * Wi-Fi Direct attempt before it (the next path starts without the session going idle), so a
     * restart during the hotspot or USB attempt is not counted against Wi-Fi Direct.
     */
    fun starting(context: Context, path: WirelessPath?) = if (path == WirelessPath.WIFI_DIRECT) started(context) else ended(context)

    /** The attempt connected: from here it can prove that the firmware copes ([PROVEN_MILLIS]). */
    fun connected(context: Context) {
        if (!prefs(context).contains(KEY_ELAPSED)) started(context)
        prefs(context).edit().putLong(KEY_CONNECTED, SystemClock.elapsedRealtime()).apply()
    }

    /** The attempt or session ended while this process ran: the system did not die under it. */
    fun ended(context: Context) {
        val p = prefs(context)
        if (!p.contains(KEY_ELAPSED)) return
        val lasted = if (p.contains(KEY_CONNECTED)) SystemClock.elapsedRealtime() - p.getLong(KEY_CONNECTED, 0) else 0L
        val edit = clearMarker(p.edit())
        if (lasted >= PROVEN_MILLIS) {
            edit.remove(KEY_STRIKES).remove(KEY_NOTICE)
            if (p.contains(KEY_BLOCKED_BUILD)) {
                edit.remove(KEY_BLOCKED_BUILD).remove(KEY_BLOCKED_SINCE)
                EventLog.add("CarLink", "Wi-Fi Direct stayed up ${lasted / 1000} s; Automatic may use it again")
            }
        }
        edit.apply()
    }

    private fun clearMarker(edit: android.content.SharedPreferences.Editor) =
        edit.remove(KEY_ZYGOTE).remove(KEY_ELAPSED).remove(KEY_BOOT_ID).remove(KEY_BOOT_WALL).remove(KEY_CONNECTED)

    /** At the main process's start: did the system die under the last Wi-Fi Direct attempt? */
    fun checkAfterStart(context: Context) = checkAfterStart(context, here(),
        chosenByHand = runCatching {
            com.carlink.core.settings.UnifiedSettingsStore(context).load().connectionMethod == com.carlink.core.settings.ConnectionMethod.WIFI_DIRECT
        }.getOrDefault(false),
        pauseAutomaticStarts = { com.carlink.core.settings.CarLinkPreferences(context).autoConnectPaused = true })

    /**
     * [checkAfterStart] with the process facts given (tests). [chosenByHand]: the connection method is
     * Wi-Fi Direct. [pauseAutomaticStarts] runs when Home's dialog is raised.
     */
    internal fun checkAfterStart(context: Context, now: Marker, chosenByHand: Boolean = false, pauseAutomaticStarts: () -> Unit = {}) {
        val p = prefs(context)
        if (!p.contains(KEY_ELAPSED)) return
        val marker = Marker(p.getInt(KEY_ZYGOTE, -1), p.getLong(KEY_ELAPSED, 0), p.getString(KEY_BOOT_ID, null), p.getLong(KEY_BOOT_WALL, -1))
        val edit = clearMarker(p.edit())
        val bootCheck = if (marker.bootId != null && now.bootId != null) "boot id read" else "boot id unreadable: uptime fallback"
        whyNotCounted(marker, now)?.let { why ->
            EventLog.add("CarLink", "the last Wi-Fi Direct attempt did not end cleanly, but it is not counted as a system restart: $why ($bootCheck)")
            edit.apply()
            return
        }
        val previous = p.getString(KEY_STRIKES, "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }
        val strikes = strikesAfter(previous, System.currentTimeMillis())
        edit.putString(KEY_STRIKES, strikes.joinToString(","))
        val blocked = strikes.size >= STRIKES || p.getString(KEY_BLOCKED_BUILD, null) == Build.FINGERPRINT
        val after = "${(now.elapsedMillis - marker.elapsedMillis) / 1000} s after a Wi-Fi Direct attempt started (zygote ${marker.zygotePid} -> ${now.zygotePid}, $bootCheck)"
        if (strikes.size >= STRIKES && p.getString(KEY_BLOCKED_BUILD, null) != Build.FINGERPRINT) {
            edit.putString(KEY_BLOCKED_BUILD, Build.FINGERPRINT).putLong(KEY_BLOCKED_SINCE, System.currentTimeMillis())
            EventLog.add("CarLink", "this stereo's system restarted $after, ${strikes.size} times now; " +
                "Automatic skips Wi-Fi Direct on this firmware from now on")
        } else {
            EventLog.add("CarLink", "this stereo's system restarted $after (${strikes.size} of $STRIKES)")
        }
        if (raisesNotice(blocked, chosenByHand)) {
            edit.putBoolean(KEY_NOTICE, true)
            // Otherwise the phone's Bluetooth link starts the next attempt, and the next restart, before the dialog can be read.
            runCatching(pauseAutomaticStarts)
            EventLog.add("CarLink", "Wi-Fi Direct restarted this stereo: automatic starts paused for up to " +
                "${com.carlink.core.settings.CarLinkPreferences.PAUSE_MILLIS / 60_000} min, or until the driver connects")
        }
        edit.apply()
        // The stereo just came back from the restart; Home may not be on screen. Where Home asks its
        // question about it, saying it here too would be twice.
        val app = context.applicationContext
        val asks = raisesNotice(blocked, chosenByHand)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (!asks || !AppFront.inFront(app)) runCatching {
                android.widget.Toast.makeText(app, com.carlink.core.R.string.carlink_core_wifi_direct_restarted, android.widget.Toast.LENGTH_LONG).show()
            }
        }, if (asks) HOME_SHOWS_MILLIS else 0L)
    }

    /** How long Home may take to come to the front after a start, before the short message speaks for its question. */
    private const val HOME_SHOWS_MILLIS = 5_000L

    /** This process's facts, as a marker. */
    private fun here(): Marker {
        val elapsed = SystemClock.elapsedRealtime()
        return Marker(zygotePid(), elapsed, bootId(), System.currentTimeMillis() - elapsed)
    }

    /** The kernel's id of this boot: new at every real boot, unchanged when only the system restarts. Null when unreadable. */
    private fun bootId(): String? =
        runCatching { java.io.File("/proc/sys/kernel/random/boot_id").readText().trim().takeIf { it.isNotEmpty() } }.getOrNull()

    private fun zygotePid(): Int = runCatching { android.system.Os.getppid() }.getOrDefault(-1)

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
