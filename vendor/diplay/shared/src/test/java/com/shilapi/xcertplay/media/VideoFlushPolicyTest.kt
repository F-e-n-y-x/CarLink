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
        p.onFlushed()
        repeat(3) { p.onFed(0) }
        assertFalse(p.stalled(ms(2_000))) // too few frames to judge
        p.onFed(0)
        assertFalse(p.stalled(ms(999)))
        assertTrue(p.stalled(ms(1_000)))
        p.onFailed()
        assertFalse(p.stalled(ms(5_000)))
        assertFalse(p.canFlush(Cause.BACKLOG, true))
    }

    @Test fun anOutputClearsTheWatch() {
        val p = VideoFlushPolicy(true)
        p.onFlushed()
        repeat(10) { p.onFed(0) }
        p.onOutput()
        assertFalse(p.stalled(ms(5_000)))
        assertTrue(p.canFlush(Cause.BACKLOG, true))
    }

    @Test fun aKeyframeWaitAfterTheFlushIsNotAFailure() {
        val p = VideoFlushPolicy(true)
        p.onFlushed() // at t=0; the next IDR comes 900 ms later
        repeat(4) { p.onFed(ms(900)) }
        // The first output follows 200 ms after the first frame fed, at t=1100: not stalled.
        assertFalse(p.stalled(ms(1_099)))
        p.onOutput()
        assertFalse(p.stalled(ms(1_100)))
        assertTrue(p.canFlush(Cause.BACKLOG, true))
    }
}
