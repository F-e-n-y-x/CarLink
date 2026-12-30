package com.andrerinas.openheadunit.aap

/**
 * CarLink: the one head unit ping timer of a session ([HeadUnitPingPolicy] counts, this schedules).
 *
 * [start] arms it once per session, after the handshake, from [AapTransport.startReading]; a
 * second start in the same session (the surface and the handshake both call startReading) is
 * ignored. [stop] ends the session's timer, from [AapTransport.quit] and from the next
 * [AapTransport.startHandshake]. Every tick carries its session's token: a tick of an old session,
 * already queued or running while a reconnect starts a new one, neither pings nor reschedules, so a
 * reconnect never leaves two timers running.
 *
 * Pure (the [Scheduler] posts) so it is unit tested; the transport posts to its send thread.
 */
internal class HeadUnitPingSchedule(
    private val scheduler: Scheduler,
    private val intervalMs: Long = HeadUnitPingPolicy.INTERVAL_MS,
    private val tick: () -> Unit,
) {
    interface Scheduler {
        fun post(delayMs: Long, task: Runnable)
        fun cancel(task: Runnable)
    }

    private var session = 0
    private var running = false
    private var pending: Runnable? = null

    /** Arms the timer; false (and nothing scheduled) when this session's timer already runs. */
    @Synchronized
    fun start(): Boolean {
        if (running) return false
        running = true
        session++
        schedule(session)
        return true
    }

    /** Ends this session's timer; safe to call when it is not running. */
    @Synchronized
    fun stop() {
        running = false
        session++
        pending?.let { scheduler.cancel(it) }
        pending = null
    }

    @Synchronized
    fun isRunning(): Boolean = running

    private fun schedule(token: Int) {
        val task = Runnable { fire(token) }
        pending = task
        scheduler.post(intervalMs, task)
    }

    private fun fire(token: Int) {
        synchronized(this) { if (!running || token != session) return }
        tick()
        synchronized(this) { if (running && token == session) schedule(token) }
    }
}
