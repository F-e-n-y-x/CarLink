package com.andrerinas.openheadunit.aap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [HeadUnitPingSchedule]: one ping timer per session, and a reconnect never leaves an old one running. */
class HeadUnitPingScheduleTest {
    /** A send thread that keeps every posted task, cancelled or not, so a stale one can still be run. */
    private class FakeScheduler : HeadUnitPingSchedule.Scheduler {
        val queued = mutableListOf<Runnable>()
        val everPosted = mutableListOf<Runnable>()
        override fun post(delayMs: Long, task: Runnable) { queued += task; everPosted += task }
        override fun cancel(task: Runnable) { queued.remove(task) }
        fun runQueued() { val now = queued.toList(); queued.clear(); now.forEach { it.run() } }
    }

    @Test fun aReconnectNeverLeavesAnOldTimerRunning() {
        val scheduler = FakeScheduler()
        var pings = 0
        val schedule = HeadUnitPingSchedule(scheduler) { pings++ }

        assertTrue(schedule.start())
        assertFalse("a second start in the same session adds no timer", schedule.start())
        assertEquals(1, scheduler.queued.size)
        scheduler.runQueued()
        assertEquals(1, pings)
        assertEquals("it reschedules itself, once", 1, scheduler.queued.size)

        // Disconnect and reconnect. The old session's tick is still around (a cancel that lost the
        // race with the send thread): running it must neither ping nor reschedule.
        val stale = scheduler.queued.single()
        schedule.stop()
        assertTrue(scheduler.queued.isEmpty())
        assertTrue(schedule.start())
        stale.run()
        assertEquals(1, pings)
        assertEquals("only the new session's timer", 1, scheduler.queued.size)

        repeat(3) { scheduler.runQueued() }
        assertEquals(4, pings)
        assertEquals(1, scheduler.queued.size)

        schedule.stop()
        assertFalse(schedule.isRunning())
        assertTrue(scheduler.queued.isEmpty())
        // Every task ever posted, run again after the stop: nothing pings, nothing comes back.
        scheduler.everPosted.toList().forEach { it.run() }
        assertEquals(4, pings)
        assertTrue(scheduler.queued.isEmpty())
    }
}
