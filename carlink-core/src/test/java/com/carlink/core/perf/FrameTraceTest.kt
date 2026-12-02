package com.carlink.core.perf

import org.junit.Assert.assertTrue
import org.junit.Test

class FrameTraceTest {
    private val ms = 1_000_000L

    /** One whole frame: phone time [phoneMs], arrives at [arriveMs], shown at [shownMs]. */
    private fun FrameTrace.frame(phoneMs: Long, arriveMs: Long, shownMs: Long?) {
        onMessage(arriveMs * ms, 11, 1000, phoneMs * 1000)
        onFrameComplete(arriveMs * ms)
        onQueued(arriveMs * ms, arriveMs * 1000)
        if (shownMs != null) onRendered(arriveMs * 1000, shownMs * ms) else onSkipped(1)
    }

    private fun run(block: FrameTrace.() -> Unit): List<String> = mutableListOf<String>().also { FrameTrace(it::add).block() }

    @Test fun aSilentPhoneIsBlamedOnThePhone() {
        val lines = run { frame(0, 10, 20); frame(16, 26, 36); frame(400, 410, 420) }
        assertTrue(lines.single(), lines.single().contains("cause=phone"))
    }

    @Test fun framesHeldUpOnTheWayAreBlamedOnTheLink() {
        val lines = run { frame(0, 10, 20); frame(16, 26, 36); frame(33, 343, 353) }
        assertTrue(lines.single(), lines.single().contains("cause=link"))
    }

    @Test fun framesThatArrivedButWereThrownAwayAreBlamedOnTheCar() {
        val lines = run { frame(0, 10, 20); frame(16, 26, null); frame(33, 43, 300) }
        assertTrue(lines.single(), lines.single().contains("cause=car"))
    }

    @Test fun aSteadyStreamHasNoMisses() {
        val lines = run { for (i in 0 until 60) frame(i * 16L, 10 + i * 16L, 20 + i * 16L) }
        assertTrue(lines.toString(), lines.none { it.contains("miss") })
    }
}
