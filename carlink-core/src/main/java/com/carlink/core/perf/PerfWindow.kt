package com.carlink.core.perf

/**
 * Collects samples of one measurement (frame interval, write time, queue depth) and, at most once
 * per [periodMillis], hands back a `PERF <stream> …` line with count, p50, p95, p99 and max. The
 * hot path ([add]) does not allocate: samples go into a fixed array, percentiles are taken by
 * sorting it in place when the line is due. Over [capacity] samples in one period, the oldest are
 * overwritten (a 1 s window of 60 fps frames fits the default with room to spare).
 *
 * Not thread-safe: one window per producing thread, or guard it.
 */
class PerfWindow(
    val stream: String,
    val metric: String,
    private val periodMillis: Long = 1_000,
    capacity: Int = 512,
) {
    private val samples = LongArray(capacity)
    private var size = 0
    private var next = 0
    private var total = 0L
    private var started = Long.MIN_VALUE

    /** Adds one sample; returns the period's line when one is due, else null. */
    fun add(value: Long, nowMillis: Long, extra: String = ""): String? {
        if (started == Long.MIN_VALUE) started = nowMillis
        samples[next] = value
        next = (next + 1) % samples.size
        if (size < samples.size) size++
        total++
        return if (nowMillis - started >= periodMillis) flush(nowMillis, extra) else null
    }

    /** The line for what has been collected so far (session end), or null when empty; resets. */
    fun flush(nowMillis: Long, extra: String = ""): String? {
        if (size == 0) return null
        java.util.Arrays.sort(samples, 0, size)
        val line = buildString(96) {
            append("PERF ").append(stream).append(' ').append(metric)
            append(" n=").append(total)
            append(" p50=").append(rank(50)).append(" p95=").append(rank(95)).append(" p99=").append(rank(99))
            append(" max=").append(samples[size - 1])
            if (extra.isNotEmpty()) append(' ').append(extra)
        }
        size = 0; next = 0; total = 0; started = nowMillis
        return line
    }

    /** Nearest-rank percentile of the sorted samples. */
    private fun rank(percent: Int): Long {
        val index = ((percent * size + 99) / 100 - 1).coerceIn(0, size - 1)
        return samples[index]
    }
}
