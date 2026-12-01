package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.media.CarPlayVideoTrace.Cause
import org.junit.Assert.*
import org.junit.Test

class VideoFlushPolicyTest {
    private fun ms(v: Long) = v * 1_000_000L

    @Test fun offByDefaultAndWhenNotEnabled() {
        assertFalse(VideoFlushPolicy(false).canFlush(Cause.BACKLOG, true))
    }

    @Test fun onlyBacklogAndOverflowFlushAfterAShownFrame() {
        val p = VideoFlushPolicy(true)
        assertTrue(p.canFlush(Cause.BACKLOG, true))
        assertTrue(p.canFlush(Cause.OVERFLOW, true))
        assertFalse(p.canFlush(Cause.BACKLOG, false)) // codec-specific data may not be out yet
        for (c in listOf(Cause.INPUT_STALL, Cause.INVALID, Cause.OVERSIZE)) assertFalse(c.name, p.canFlush(c, true))
    }

    @Test fun aFlushThatProducesNothingIsGivenUpAndStaysOff() {
        val p = VideoFlushPolicy(true)
        p.onFlushed(0)
        repeat(3) { p.onFed() }
        assertFalse(p.stalled(ms(2_000))) // too few frames to judge
        p.onFed()
        assertFalse(p.stalled(ms(999)))
        assertTrue(p.stalled(ms(1_000)))
        p.onFailed()
        assertFalse(p.stalled(ms(5_000)))
        assertFalse(p.canFlush(Cause.BACKLOG, true))
    }

    @Test fun anOutputClearsTheWatch() {
        val p = VideoFlushPolicy(true)
        p.onFlushed(0)
        repeat(10) { p.onFed() }
        p.onOutput()
        assertFalse(p.stalled(ms(5_000)))
        assertTrue(p.canFlush(Cause.BACKLOG, true))
    }
}
