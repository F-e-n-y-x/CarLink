package com.carlink.core.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PerfWindowTest {
    @Test fun emitsOncePerPeriodWithPercentiles() {
        val w = PerfWindow("video", "interval_ms")
        for (i in 1..99) assertNull(w.add(i.toLong(), nowMillis = i.toLong()))
        val line = w.add(100, nowMillis = 1_001, extra = "s=3")
        assertEquals("PERF video interval_ms n=100 p50=50 p95=95 p99=99 max=100 s=3", line)
        assertNull(w.flush(1_001))
    }

    @Test fun overflowKeepsNewestButCountsAll() {
        val w = PerfWindow("audio", "write_us", capacity = 4)
        for (i in 1..10) w.add(i.toLong(), 0)
        assertEquals("PERF audio write_us n=10 p50=8 p95=10 p99=10 max=10", w.flush(1))
    }

    @Test fun singleSample() {
        val w = PerfWindow("net", "rtt_ms")
        w.add(7, 0)
        assertEquals("PERF net rtt_ms n=1 p50=7 p95=7 p99=7 max=7", w.flush(5))
    }
}
