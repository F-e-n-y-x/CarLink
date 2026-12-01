package com.shilapi.xcertplay.media

/**
 * CarLink: new file. Follows the main CarPlay screen's frames from the socket to the decoder's output
 * and writes one `PERF cp-video window` line per 5 s plus one `PERF cp-video recovery` line per
 * recovery (docs/perf/LEDGER.md). Passive: it changes nothing about decoding.
 *
 * Link gaps are measured between frames as they arrive; the iPhone's own frame times (from the screen
 * header) tell a quiet phone from a slow link: `link-delay` is arrival minus the iPhone's time, less the
 * smallest such value in the window, so it grows when frames wait on the network. `latency` is arrival
 * to the decoder's release of the frame (the car's share of the delay).
 *
 * Thread-safe; every call is a handful of array stores under one lock, no allocation except at a
 * summary. [emit] gets the lines.
 */
internal class CarPlayVideoTrace(
    private val emit: (String) -> Unit,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    enum class Cause(val label: String) {
        BACKLOG("backlog"), OVERFLOW("overflow"), INPUT_STALL("input-stall"),
        INVALID("invalid-frame"), OVERSIZE("input-size"),
    }

    private val lock = Any()
    private var windowStartNs = 0L

    // Arrival side.
    private var received = 0
    private var bytes = 0L
    private var lastArrivalNs = 0L
    private var lastSenderNs = 0L
    private var phoneGapMaxNs = 0L
    private val gapsUs = IntArray(CAPACITY)
    private var gapCount = 0
    private val linkUs = LongArray(CAPACITY)
    private var linkCount = 0

    // Output side.
    private var decoded = 0
    private var shown = 0
    private val latencyUs = IntArray(CAPACITY)
    private var latencyCount = 0

    // Input and recoveries.
    private var inputWaitMaxNs = 0L
    private var inputWaits = 0
    private var recoveries = 0
    private var flushes = 0
    private var lost = 0
    private var backMsMax = 0L
    private var pending: Pending? = null

    private class Pending(val atNs: Long, val cause: Cause, val flush: Boolean, val lostQueued: Int, val lostInDecoder: Int)

    /** A frame's body has arrived (the socket thread). [senderNs] is the iPhone's frame time, 0 when unknown. */
    fun onArrival(nowNs: Long, senderNs: Long, size: Int) = synchronized(lock) {
        if (windowStartNs == 0L) windowStartNs = nowNs
        received++
        bytes += size
        if (lastArrivalNs != 0L && gapCount < CAPACITY) {
            gapsUs[gapCount++] = ((nowNs - lastArrivalNs) / 1000).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        }
        lastArrivalNs = nowNs
        if (senderNs > 0) {
            if (lastSenderNs != 0L && senderNs > lastSenderNs) phoneGapMaxNs = maxOf(phoneGapMaxNs, senderNs - lastSenderNs)
            lastSenderNs = senderNs
            if (linkCount < CAPACITY) linkUs[linkCount++] = (nowNs - senderNs) / 1000
        }
    }

    /** The decoder released a frame; [arrivalNs] is when it arrived, 0 when unknown. */
    fun onOutput(nowNs: Long, arrivalNs: Long, wasShown: Boolean) = synchronized(lock) {
        decoded++
        if (!wasShown) return@synchronized
        shown++
        if (arrivalNs > 0 && nowNs >= arrivalNs && latencyCount < CAPACITY) {
            latencyUs[latencyCount++] = ((nowNs - arrivalNs) / 1000).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        }
        pending?.let { p ->
            pending = null
            val backMs = (nowNs - p.atNs) / 1_000_000
            backMsMax = maxOf(backMsMax, backMs)
            emit("PERF cp-video recovery cause=${p.cause.label} mode=${if (p.flush) "flush" else "rebuild"} " +
                "lost=${p.lostQueued + p.lostInDecoder} queued=${p.lostQueued} in-decoder=${p.lostInDecoder} back-ms=$backMs")
        }
    }

    /** Time spent waiting for a free decoder input buffer for one frame. */
    fun onInputWait(waitNs: Long) = synchronized(lock) {
        inputWaitMaxNs = maxOf(inputWaitMaxNs, waitNs)
        if (waitNs >= INPUT_WAIT_NS) inputWaits++
    }

    /** A recovery began: [lostQueued] frames dropped from the queue (the one in hand included), [lostInDecoder] inside the codec. */
    fun onRecovery(nowNs: Long, cause: Cause, flush: Boolean, lostQueued: Int, lostInDecoder: Int) = synchronized(lock) {
        if (windowStartNs == 0L) windowStartNs = nowNs
        recoveries++
        if (flush) flushes++
        lost += lostQueued + lostInDecoder
        // A recovery that never got a picture before the next one is reported with back-ms=-1.
        pending?.let { p ->
            emit("PERF cp-video recovery cause=${p.cause.label} mode=${if (p.flush) "flush" else "rebuild"} " +
                "lost=${p.lostQueued + p.lostInDecoder} queued=${p.lostQueued} in-decoder=${p.lostInDecoder} back-ms=-1")
        }
        pending = Pending(nowNs, cause, flush, lostQueued, lostInDecoder)
    }

    /** Emits the window line when 5 s have passed; call from the decoder's worker. */
    fun tick() {
        val line = synchronized(lock) {
            val now = nanoTime()
            if (windowStartNs == 0L) return
            val spanNs = now - windowStartNs
            if (spanNs < WINDOW_NS) return
            val line = if (received == 0 && decoded == 0 && recoveries == 0) null else format(spanNs / 1e9)
            reset(now)
            line
        }
        line?.let(emit)
    }

    private fun format(seconds: Double): String {
        val linkMin = if (linkCount == 0) 0L else linkUs.copyOf(linkCount).min()
        val link = LongArray(linkCount) { linkUs[it] - linkMin }.also { it.sort() }
        val gaps = gapsUs.copyOf(gapCount).also { it.sort() }
        val latency = latencyUs.copyOf(latencyCount).also { it.sort() }
        return "PERF cp-video window %.1fs rx=%d decoded=%d shown=%d rx-avg=%.1f shown-avg=%.1f kbps-avg=%d ".format(java.util.Locale.ROOT, 
            seconds, received, decoded, shown, received / seconds, shown / seconds, (bytes * 8 / 1000 / seconds).toLong()) +
            "gap-p50=%d gap-p95=%d gap-max=%d phone-gap-max=%d link-delay-p95=%d link-delay-max=%d ".format(java.util.Locale.ROOT, 
                ms(pct(gaps, 50)), ms(pct(gaps, 95)), ms(pct(gaps, 100)), phoneGapMaxNs / 1_000_000,
                ms(pctL(link, 95)), ms(pctL(link, 100))) +
            "latency-p50=%d latency-p95=%d latency-max=%d input-wait-max=%d input-stalls=%d recoveries=%d flushes=%d lost=%d back-ms-max=%d".format(java.util.Locale.ROOT, 
                ms(pct(latency, 50)), ms(pct(latency, 95)), ms(pct(latency, 100)), inputWaitMaxNs / 1_000_000,
                inputWaits, recoveries, flushes, lost, backMsMax)
    }

    private fun reset(now: Long) {
        windowStartNs = now
        received = 0; bytes = 0; phoneGapMaxNs = 0; gapCount = 0; linkCount = 0
        decoded = 0; shown = 0; latencyCount = 0
        inputWaitMaxNs = 0; inputWaits = 0; recoveries = 0; flushes = 0; lost = 0; backMsMax = 0
    }

    private fun ms(micros: Long) = micros / 1000
    private fun pct(sorted: IntArray, p: Int): Long = if (sorted.isEmpty()) 0 else sorted[(sorted.size - 1) * p / 100].toLong()
    private fun pctL(sorted: LongArray, p: Int): Long = if (sorted.isEmpty()) 0 else sorted[(sorted.size - 1) * p / 100]

    companion object {
        const val WINDOW_NS = 5_000_000_000L
        private const val CAPACITY = 1024
        /** A wait for an input buffer longer than this counts as an input stall (the pump gives up at 500 ms). */
        const val INPUT_WAIT_NS = 20_000_000L
    }
}
