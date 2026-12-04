package com.shilapi.xcertplay.media

import org.junit.Assert.*
import org.junit.Test

class CarPlayVideoTraceTest {
    private val lines = ArrayList<String>()
    private var now = 0L
    private val trace = CarPlayVideoTrace({ lines += it }, { now })
    private fun ms(v: Long) = v * 1_000_000L

    private fun frames(count: Int, intervalMs: Long, latencyMs: Long = 30) {
        repeat(count) {
            now += ms(intervalMs)
            trace.onArrival(now, now + 5_000_000_000L, 1000)
            trace.onOutput(now + ms(latencyMs), now, true)
        }
    }

    @Test fun windowCountsFramesAndPercentiles() {
        trace.onArrival(1, 0, 10) // opens the window
        frames(300, 16)
        now = ms(5_001)
        trace.tick()
        assertEquals(1, lines.size)
        val line = lines.single()
        assertTrue(line, line.startsWith("PERF cp-video window 5.0s rx=301 decoded=300 shown=300"))
        assertTrue(line, "gap-p50=16" in line)
        assertTrue(line, "latency-p50=30" in line && "latency-max=30" in line)
        assertTrue(line, "recoveries=0 flushes=0 lost=0" in line)
    }

    @Test fun nothingIsWrittenBeforeTheWindowEndsOrWhenIdle() {
        frames(10, 16)
        trace.tick()
        assertTrue(lines.isEmpty())
        val idle = CarPlayVideoTrace({ lines += it }, { now })
        now += ms(6_000)
        idle.tick()
        assertTrue(lines.isEmpty())
    }

    @Test fun linkDelayGrowsWhenAFrameWaitsOnTheNetwork() {
        trace.onArrival(1, 0, 1)
        frames(50, 16)
        // One frame arrives 400 ms late relative to the iPhone's own clock.
        now += ms(16)
        val sender = now + 5_000_000_000L
        trace.onArrival(now + ms(400), sender, 1000)
        now = ms(5_001)
        trace.tick()
        val line = lines.single()
        assertTrue(line, "link-delay-max=4" in line) // about 400 ms over the window's best
        assertTrue(line, "gap-max=4" in line)
    }

    @Test fun recoveryIsReportedWhenThePictureReturns() {
        trace.onRecovery(ms(1_000), CarPlayVideoTrace.Cause.BACKLOG, true, lostQueued = 7, lostInDecoder = 2)
        assertTrue(lines.isEmpty())
        trace.onOutput(ms(1_130), ms(1_100), true)
        assertEquals("PERF cp-video recovery cause=backlog mode=flush lost=9 queued=7 in-decoder=2 back-ms=130", lines.single())
        trace.onOutput(ms(1_200), ms(1_150), true)
        assertEquals(1, lines.size)
    }

    @Test fun aRecoveryWithoutAPictureBeforeTheNextOneSaysSo() {
        trace.onRecovery(ms(1_000), CarPlayVideoTrace.Cause.OVERFLOW, false, 60, 0)
        trace.onRecovery(ms(2_000), CarPlayVideoTrace.Cause.INPUT_STALL, false, 1, 3)
        assertEquals("PERF cp-video recovery cause=overflow mode=rebuild lost=60 queued=60 in-decoder=0 back-ms=-1", lines.single())
    }

    @Test fun parkedOutputIsDecodedButNotShown() {
        trace.onArrival(1, 0, 1)
        trace.onOutput(ms(10), ms(5), false)
        now = ms(5_001)
        trace.tick()
        assertTrue(lines.single(), "decoded=1 shown=0" in lines.single())
    }

    @Test fun inputWaitsOverTheLimitAreStalls() {
        trace.onArrival(1, 0, 1)
        trace.onInputWait(ms(2))
        trace.onInputWait(ms(450))
        now = ms(5_001)
        trace.tick()
        assertTrue(lines.single(), "input-wait-max=450 input-stalls=1" in lines.single())
    }

    @Test fun lostCountsAcrossRecoveriesInTheWindow() {
        trace.onArrival(1, 0, 1)
        trace.onRecovery(ms(10), CarPlayVideoTrace.Cause.BACKLOG, true, 5, 1)
        trace.onRecovery(ms(20), CarPlayVideoTrace.Cause.BACKLOG, false, 3, 0)
        now = ms(5_001)
        trace.tick()
        assertTrue(lines.last(), "recoveries=2 flushes=1 lost=9" in lines.last())
    }
}
