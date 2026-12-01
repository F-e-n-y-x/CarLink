package com.carlink.core.perf

/**
 * Follows each Android Auto video frame from the phone to the screen and says where a gap on the
 * screen came from (PERF frame / PERF miss lines, docs/perf/LEDGER.md).
 *
 * Per frame: the phone's own frame time (from the stream), when its first and last bytes arrived,
 * when it entered the decoder, and when the codec reports it on screen. The phone's clock is not
 * the car's, so the link delay is relative: arrival minus phone time, less the smallest such value
 * in the last [BASELINE_NS]. A screen gap over [MISS_NS] is blamed on:
 * - phone: the phone's own frame times are as far apart as the gap (it sent nothing new);
 * - link: the frame that ended the gap arrived late compared with the one before it;
 * - car: frames arrived but were decoded or shown late, or were thrown away;
 * - mixed: none of these explains at least half of the gap.
 *
 * Thread-safe; [sink] gets one line per [WINDOW_NS] and one per miss.
 */
class FrameTrace(private val sink: (String) -> Unit) {

    private class Frame(val phoneUs: Long, val firstNs: Long) {
        var lastNs = firstNs
        var bytes = 0
        var linkMs = 0.0
        var ptsUs = -1L
        var renderNs = 0L
    }

    private val lock = Any()
    private var building: Frame? = null
    private val complete = ArrayDeque<Frame>()
    private val byPts = LinkedHashMap<Long, Frame>()
    private val delays = ArrayDeque<Pair<Long, Long>>() // (arrival ns, arrival - phone, µs)
    private var lastShown: Frame? = null
    private var unshownSinceLast = 0

    // Window sums.
    private var windowStartNs = 0L
    private var phoneFrames = 0
    private var shownFrames = 0
    private var skipped = 0
    private var bytes = 0L
    private var maxPhoneGapMs = 0.0
    private var lastPhoneUs = -1L
    private val linkMs = ArrayList<Double>()
    private val transferMs = ArrayList<Double>()
    private val carMs = ArrayList<Double>()
    private val misses = IntArray(Cause.entries.size)
    private var missedMs = 0.0

    enum class Cause { PHONE, LINK, CAR, MIXED }

    fun onMessage(nowNs: Long, flags: Int, size: Int, phoneUs: Long) = synchronized(lock) {
        roll(nowNs)
        bytes += size
        val first = flags and FIRST != 0
        if (first && phoneUs >= 0) {
            building = Frame(phoneUs, nowNs)
            phoneFrames++
            if (lastPhoneUs >= 0) maxPhoneGapMs = maxOf(maxPhoneGapMs, (phoneUs - lastPhoneUs) / 1000.0)
            lastPhoneUs = phoneUs
        }
        building?.let { it.lastNs = nowNs; it.bytes += size }
    }

    fun onFrameComplete(arrivalNs: Long) = synchronized(lock) {
        val f = building ?: return@synchronized
        building = null
        val delayUs = f.lastNs / 1000 - f.phoneUs
        delays.addLast(f.lastNs to delayUs)
        while (delays.isNotEmpty() && delays.first().first < arrivalNs - BASELINE_NS) delays.removeFirst()
        f.linkMs = (delayUs - delays.minOf { it.second }) / 1000.0
        linkMs += f.linkMs
        transferMs += (f.lastNs - f.firstNs) / 1e6
        complete.addLast(f)
        while (complete.size > MAX_PENDING) complete.removeFirst()
    }

    fun onQueued(arrivalNs: Long, ptsUs: Long) = synchronized(lock) {
        // Frames enter the codec in arrival order; one dropped on the way is skipped over.
        var match: Frame? = null
        while (complete.isNotEmpty() && complete.first().lastNs <= arrivalNs + MATCH_SLACK_NS) match = complete.removeFirst()
        match ?: return@synchronized
        match.ptsUs = ptsUs
        byPts[ptsUs] = match
        if (byPts.size > MAX_PENDING) byPts.remove(byPts.keys.first())
    }

    fun onSkipped(count: Int) = synchronized(lock) {
        skipped += count
        unshownSinceLast += count
    }

    fun onRendered(ptsUs: Long, systemNs: Long) = synchronized(lock) {
        roll(systemNs)
        val f = byPts.remove(ptsUs) ?: return@synchronized
        f.renderNs = systemNs
        shownFrames++
        carMs += (systemNs - f.lastNs) / 1e6
        val prev = lastShown
        if (prev != null && systemNs > prev.renderNs) {
            val gapMs = (systemNs - prev.renderNs) / 1e6
            if (gapMs >= MISS_NS / 1e6) miss(prev, f, gapMs)
        }
        lastShown = f
        unshownSinceLast = 0
    }

    private fun miss(a: Frame, b: Frame, gapMs: Double) {
        val phoneGapMs = (b.phoneUs - a.phoneUs) / 1000.0
        val linkGrowthMs = b.linkMs - a.linkMs
        val carLateMs = (b.renderNs - b.lastNs) / 1e6 - (a.renderNs - a.lastNs) / 1e6
        val cause = when {
            phoneGapMs >= gapMs * 0.8 -> Cause.PHONE
            linkGrowthMs >= gapMs * 0.5 -> Cause.LINK
            carLateMs >= gapMs * 0.5 || unshownSinceLast > 0 -> Cause.CAR
            else -> Cause.MIXED
        }
        misses[cause.ordinal]++
        missedMs += gapMs
        sink("frame miss %d ms cause=%s phone-gap=%d ms link-delay=%d->%d ms car=%d->%d ms thrown-away=%d bytes=%d".format(
            gapMs.toLong(), cause.name.lowercase(), phoneGapMs.toLong(), a.linkMs.toLong(), b.linkMs.toLong(),
            ((a.renderNs - a.lastNs) / 1_000_000), ((b.renderNs - b.lastNs) / 1_000_000), unshownSinceLast, b.bytes))
    }

    private fun roll(nowNs: Long) {
        if (windowStartNs == 0L) windowStartNs = nowNs
        val spanNs = nowNs - windowStartNs
        if (spanNs < WINDOW_NS) return
        val s = spanNs / 1e9
        if (phoneFrames > 0 || shownFrames > 0) {
            sink(("frame window %.1fs phone=%.0ffps shown=%.0ffps thrown-away=%d %dkbps phone-gap-max=%d ms " +
                "link-delay p50=%d p95=%d max=%d ms transfer p95=%d ms car p50=%d p95=%d ms " +
                "misses phone=%d link=%d car=%d mixed=%d (%d ms dark)").format(
                s, phoneFrames / s, shownFrames / s, skipped, (bytes * 8 / 1000 / s).toLong(), maxPhoneGapMs.toLong(),
                pct(linkMs, 50), pct(linkMs, 95), pct(linkMs, 100), pct(transferMs, 95), pct(carMs, 50), pct(carMs, 95),
                misses[0], misses[1], misses[2], misses[3], missedMs.toLong()))
        }
        windowStartNs = nowNs
        phoneFrames = 0; shownFrames = 0; skipped = 0; bytes = 0; maxPhoneGapMs = 0.0; missedMs = 0.0
        linkMs.clear(); transferMs.clear(); carMs.clear(); misses.fill(0)
    }

    private fun pct(values: List<Double>, p: Int): Long {
        if (values.isEmpty()) return 0
        val sorted = values.sorted()
        return sorted[((sorted.size - 1) * p / 100.0).toInt()].toLong()
    }

    companion object {
        /** Android Auto's media fragment flags: bit 0 = first fragment (9 first, 11 whole, 8 middle, 10 last). */
        private const val FIRST = 0x1
        const val WINDOW_NS = 5_000_000_000L
        const val MISS_NS = 100_000_000L
        const val BASELINE_NS = 30_000_000_000L
        private const val MATCH_SLACK_NS = 1_000_000L
        private const val MAX_PENDING = 240
    }
}
