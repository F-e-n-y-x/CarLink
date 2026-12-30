package com.andrerinas.openheadunit.aap

/**
 * CarLink: the head unit's own AAP keepalive.
 *
 * In Android Auto the car pings the phone: `PingRequest` goes car to phone and `PingResponse`
 * phone to car (openauto sends one every 5 s and quits after two unanswered). DiAuto only answered
 * the phone's pings and sent none, while a Wi-Fi session ends after 15 s with nothing read
 * ([AapReadSingleMessage]). With the projection closed and no audio playing the phone sent nothing
 * at all, so the session dropped 15 s after the driver went to Home (trial3, 2026-12-15).
 *
 * A ping every [INTERVAL_MS] gives the phone something to answer. Any reply is read, which restarts
 * the read timeout; a phone that answers none of the three pings inside it is gone.
 *
 * Pure and clock-free (the caller passes elapsedRealtime milliseconds) so it is unit tested;
 * [AapTransport] sends. Sent from the send thread and answered on the poll thread, hence the locks.
 */
internal class HeadUnitPingPolicy {
    private var sent = 0
    private var answered = 0
    private var sinceReply = 0
    private var lastRttMs = -1L
    private var nextSummaryMs = 0L

    /** A new session: every count starts again. */
    @Synchronized
    fun reset(nowMs: Long) {
        sent = 0
        answered = 0
        sinceReply = 0
        lastRttMs = -1L
        nextSummaryMs = nowMs + SUMMARY_INTERVAL_MS
    }

    /** Counts a ping sent at [nowMs] and returns the timestamp to put in it (the phone echoes it). */
    @Synchronized
    fun onSent(nowMs: Long): Long {
        sent++
        sinceReply++
        return nowMs
    }

    /** The phone answered; [echoedTimestamp] is the one this head unit sent. */
    @Synchronized
    fun onReply(echoedTimestamp: Long, nowMs: Long) {
        answered++
        sinceReply = 0
        val rtt = nowMs - echoedTimestamp
        if (rtt in 0..MAX_PLAUSIBLE_RTT_MS) lastRttMs = rtt
    }

    /** Pings sent since the last answer. */
    @Synchronized
    fun pingsUnanswered(): Int = sinceReply

    /** The summary once every [SUMMARY_INTERVAL_MS], otherwise null. */
    @Synchronized
    fun summaryIfDue(nowMs: Long): String? {
        if (nowMs < nextSummaryMs) return null
        nextSummaryMs = nowMs + SUMMARY_INTERVAL_MS
        return "head unit pings sent=$sent answered=$answered lastRttMs=" + (if (lastRttMs < 0) "none" else lastRttMs.toString())
    }

    /** The read timeout's detail fields (`key=value;...`). [lastMessageAgeMs] is null when nothing was read. */
    @Synchronized
    fun timeoutDetail(lastMessageAgeMs: Long?): String =
        "pingsUnanswered=$sinceReply;lastMessageAgeMs=" + (lastMessageAgeMs?.toString() ?: "none")

    companion object {
        const val INTERVAL_MS = 5_000L
        const val SUMMARY_INTERVAL_MS = 60_000L
        private const val MAX_PLAUSIBLE_RTT_MS = 60_000L

        /** Only a socket session has a read timeout to keep from firing; USB reads wait without one. */
        fun appliesTo(isSocket: Boolean): Boolean = isSocket
    }
}
