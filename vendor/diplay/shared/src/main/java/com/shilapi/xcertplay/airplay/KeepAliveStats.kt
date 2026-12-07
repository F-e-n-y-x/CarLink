package com.shilapi.xcertplay.airplay

/**
 * CarLink: new file. Counts the iPhone's UDP keepalive beacons (experiment `cp-keepalive`, which
 * advertises `keepAliveLowPower`) and writes a `PERF cp-keepalive window` line per 5 s. The thread that
 * receives them calls it, once a second even when nothing arrives, so a silent iPhone shows as a growing
 * `since-last-ms`. Not thread-safe: one thread.
 */
internal class KeepAliveStats(private val startNs: Long) {
    var total = 0
        private set
    private var lastBeaconNs = 0L
    private var windowStartNs = startNs
    private var beacons = 0
    private var bytes = 0L
    private var gapMaxNs = 0L

    private fun lastOrStart() = if (lastBeaconNs != 0L) lastBeaconNs else startNs

    fun onBeacon(nowNs: Long, size: Int) {
        gapMaxNs = maxOf(gapMaxNs, nowNs - lastOrStart())
        lastBeaconNs = nowNs
        total++
        beacons++
        bytes += size
    }

    /** Milliseconds since the last beacon, or since the session began when none came. */
    fun sinceLastMs(nowNs: Long): Long = (nowNs - lastOrStart()) / 1_000_000

    /** The window line when 5 s have passed, else null. */
    fun window(nowNs: Long): String? {
        val span = nowNs - windowStartNs
        if (span < WINDOW_NS) return null
        // A gap still open at the end of the window counts too.
        val gapMs = maxOf(gapMaxNs, nowNs - lastOrStart()) / 1_000_000
        val line = "PERF cp-keepalive window %.1fs beacons=%d bytes=%d gap-max=%d".format(java.util.Locale.ROOT, 
            span / 1e9, beacons, bytes, gapMs)
        windowStartNs = nowNs
        beacons = 0; bytes = 0; gapMaxNs = 0
        return line
    }

    /** The line for the end of the session; [reason] is the control connection's close reason. */
    fun end(nowNs: Long, reason: String, asked: Boolean = true): String =
        "PERF cp-keepalive end asked=%b reason=%s beacons=%d since-last-ms=%d tcp-liveness=%s".format(java.util.Locale.ROOT, 
            asked, reason.replace(Regex("[\\s=]+"), "_").take(60), total, sinceLastMs(nowNs),
            if (tcpLivenessFired(reason)) "fired" else "no")

    companion object {
        const val WINDOW_NS = 5_000_000_000L

        /** TCP keepalive or the user timeout ends a dead connection with ETIMEDOUT. */
        fun tcpLivenessFired(closeReason: String): Boolean =
            closeReason.contains("timed out", ignoreCase = true) || closeReason.contains("ETIMEDOUT")
    }
}
