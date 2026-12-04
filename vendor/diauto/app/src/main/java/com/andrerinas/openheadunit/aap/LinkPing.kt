package com.andrerinas.openheadunit.aap

/**
 * CarLink: the head unit's own ping to the phone, as BYD's receiver sends it
 * (docs/perf/OFFICIAL_AA_RECEIVER.md #2: interval 1000 ms, timeout 3000 ms), wireless
 * only, as a measurement in debug and field builds and, behind the experiment `aa-ping-failfast`,
 * as BYD's teardown.
 *
 * Pure bookkeeping, driven by a timer: [tick] says whether to send a ping now or whether the link
 * is declared dead; [onSent] and [onResponse] match each answer to its request by the timestamp the
 * phone echoes. Nothing here ends a session unless [failFast] is set, and even then only after the
 * first answer ([armed]), so a slow start is never killed.
 *
 * Interval and timeout live in [Timing] so a later experiment can tune them in one place.
 */
internal class LinkPing(
    private val failFast: Boolean,
    private val timing: Timing = DEFAULT_TIMING,
) {
    /** BYD's defaults. */
    data class Timing(val intervalMs: Long = 1000L, val timeoutMs: Long = 3000L)

    enum class Action { NONE, SEND, TIMEOUT }

    private val lock = Any()

    // Pings sent and not yet answered: timestamps and send times, oldest first, a small ring.
    private val pendingTs = LongArray(MAX_PENDING)
    private val pendingAt = LongArray(MAX_PENDING)
    private var pendingHead = 0
    private var pendingSize = 0

    private var lastSentMs = -1L
    private var lastAnswerMs = -1L
    private var lastRttMs = -1L
    private var armed = false
    private var fired = false
    private var wouldTimeoutOpen = false

    // Counters for the summary window; the session totals are kept for the fire line.
    private var sent = 0
    private var answered = 0
    private var unanswered = 0
    private var wouldTimeout = 0
    private var fires = 0
    private var gapMaxMs = 0L
    private val rtts = IntArray(MAX_RTTS)
    private var rttCount = 0
    private var windowStartMs = -1L
    private var totalSent = 0
    private var totalAnswered = 0

    /** True once the phone has answered a ping in this session. */
    val isArmed: Boolean get() = synchronized(lock) { armed }

    /** What the timer should do at [nowMs]. At most one ping per interval; TIMEOUT at most once. */
    fun tick(nowMs: Long): Action = synchronized(lock) {
        if (windowStartMs < 0) windowStartMs = nowMs
        if (pendingSize > 0) {
            val age = nowMs - pendingAt[pendingHead]
            // Longest silence seen, counted from the last answer (or the first ping before any).
            val silentSince = if (lastAnswerMs >= 0) lastAnswerMs else pendingAt[pendingHead]
            gapMaxMs = maxOf(gapMaxMs, nowMs - silentSince)
            if (age >= timing.timeoutMs && armed && !fired) {
                if (!wouldTimeoutOpen) { wouldTimeoutOpen = true; wouldTimeout++ }
                if (failFast) {
                    fired = true
                    fires++
                    return Action.TIMEOUT
                }
            }
        }
        if (lastSentMs < 0 || nowMs - lastSentMs >= timing.intervalMs) Action.SEND else Action.NONE
    }

    /** A ping with [timestamp] went out at [nowMs]. */
    fun onSent(timestamp: Long, nowMs: Long) = synchronized(lock) {
        if (pendingSize == MAX_PENDING) dropOldest()
        val i = (pendingHead + pendingSize) % MAX_PENDING
        pendingTs[i] = timestamp
        pendingAt[i] = nowMs
        pendingSize++
        lastSentMs = nowMs
        sent++
        totalSent++
    }

    /** The phone answered with [timestamp] at [nowMs]; returns the round trip in ms, or -1 for an unknown timestamp. */
    fun onResponse(timestamp: Long, nowMs: Long): Long = synchronized(lock) {
        var found = -1
        for (k in 0 until pendingSize) if (pendingTs[(pendingHead + k) % MAX_PENDING] == timestamp) { found = k; break }
        if (found < 0) return -1L
        val rtt = nowMs - pendingAt[(pendingHead + found) % MAX_PENDING]
        // Older pings the phone skipped are unanswered; this one and everything before it is settled.
        repeat(found) { dropOldest() }
        pendingHead = (pendingHead + 1) % MAX_PENDING
        pendingSize--
        if (lastAnswerMs >= 0) gapMaxMs = maxOf(gapMaxMs, nowMs - lastAnswerMs)
        lastAnswerMs = nowMs
        lastRttMs = rtt
        armed = true
        wouldTimeoutOpen = false
        answered++
        totalAnswered++
        if (rttCount < MAX_RTTS) rtts[rttCount++] = rtt.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        rtt
    }

    /**
     * The line for the moment the teardown fires: gap, last round trip, pings sent and answered.
     * `gap` is the silence since the last answer. The timeout counts from the oldest unanswered
     * ping, which went out up to one interval after that answer, so the gap at the moment of the
     * teardown is about 3.0 to 4.25 s (3 s timeout, 1 s interval, 250 ms timer), not 3.0.
     */
    fun fireLine(nowMs: Long): String = synchronized(lock) {
        val gap = if (lastAnswerMs >= 0) nowMs - lastAnswerMs else -1L
        "ping failfast fired gap=${gap}ms last-rtt=${lastRttMs}ms sent=$totalSent answered=$totalAnswered timeout=${timing.timeoutMs}ms"
    }

    /**
     * The rolling summary every [WINDOW_MS], when a ping went out in it:
     * `ping window 5.0s sent=5 answered=5 unanswered=0 rtt p50=12 p95=80 max=95 ms gap-max=1010 ms would-timeout=0 fired=0`.
     */
    fun summary(nowMs: Long, force: Boolean = false): String? = synchronized(lock) {
        if (windowStartMs < 0 || (!force && nowMs - windowStartMs < WINDOW_MS)) return null
        val span = (nowMs - windowStartMs) / 1000.0
        val line = if (sent == 0) null else {
            java.util.Arrays.sort(rtts, 0, rttCount)
            fun pct(p: Int) = if (rttCount == 0) 0 else rtts[((rttCount - 1) * p / 100.0).toInt()]
            String.format(java.util.Locale.ROOT,
                "ping window %.1fs sent=%d answered=%d unanswered=%d rtt p50=%d p95=%d max=%d ms gap-max=%d ms would-timeout=%d fired=%d",
                span, sent, answered, unanswered, pct(50), pct(95), pct(100), gapMaxMs, wouldTimeout, fires)
        }
        windowStartMs = nowMs
        sent = 0; answered = 0; unanswered = 0; wouldTimeout = 0; fires = 0; rttCount = 0
        gapMaxMs = if (lastAnswerMs >= 0 && pendingSize > 0) nowMs - lastAnswerMs else 0L
        line
    }

    private fun dropOldest() {
        pendingHead = (pendingHead + 1) % MAX_PENDING
        pendingSize--
        unanswered++
    }

    companion object {
        const val MAX_PENDING = 8
        const val MAX_RTTS = 16
        const val WINDOW_MS = 5000L

        /**
         * Whether the session sends pings at all: wireless only, and only when the experiment is on
         * or the host marks a measuring build (debug or field). Never on USB, never in a plain release.
         */
        fun pingWanted(wireless: Boolean, measure: Boolean, experiments: Set<String>): Boolean =
            wireless && (measure || com.andrerinas.openheadunit.HostIntegration.EXPERIMENT_PING_FAILFAST in experiments)

        /**
         * Whether the session ends on a silent ping: the experiment is on and the link is wireless. A
         * USB link does not go quiet the way a Wi-Fi one does, and a silent phone on a cable is a
         * different failure with its own handling.
         */
        fun failFastWanted(wireless: Boolean, experiments: Set<String>): Boolean =
            wireless && com.andrerinas.openheadunit.HostIntegration.EXPERIMENT_PING_FAILFAST in experiments

        /** The one place interval and timeout are set (BYD's values). */
        val DEFAULT_TIMING = Timing()
    }
}

/**
 * CarLink: one timer step of the ping, free of Android so a test can drive it with a fake clock.
 * The caller runs [tick] every 250 ms on a thread of its own (never the send thread). [sendPing]
 * must only queue the message; a write that blocks elsewhere then cannot delay [onTimeout].
 */
internal class LinkPingDriver(
    private val ping: LinkPing,
    private val clock: () -> Long,
    private val sendPing: (timestamp: Long) -> Unit,
    private val log: (String) -> Unit,
    private val onTimeout: () -> Unit,
) {
    private var seq = 0L

    /** One step; false once the link is declared dead and the timer must stop. */
    fun tick(): Boolean {
        val now = clock()
        when (ping.tick(now)) {
            LinkPing.Action.SEND -> {
                val ts = ++seq
                ping.onSent(ts, now)
                sendPing(ts)
            }
            LinkPing.Action.TIMEOUT -> {
                log(ping.fireLine(now))
                ping.summary(now, force = true)?.let(log)
                onTimeout()
                return false
            }
            LinkPing.Action.NONE -> Unit
        }
        ping.summary(now)?.let(log)
        return true
    }

    fun onResponse(timestamp: Long) {
        ping.onResponse(timestamp, clock())
    }

    /** The session ended: the last window goes to the log. */
    fun close() {
        ping.summary(clock(), force = true)?.let(log)
    }
}
