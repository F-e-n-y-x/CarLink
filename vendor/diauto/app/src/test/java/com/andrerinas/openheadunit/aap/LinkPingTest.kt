package com.andrerinas.openheadunit.aap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkPingTest {
    private fun LinkPing.sendAt(ts: Long, now: Long) {
        assertEquals(LinkPing.Action.SEND, tick(now))
        onSent(ts, now)
    }

    @Test fun sendsOncePerInterval() {
        val p = LinkPing(failFast = false)
        p.sendAt(1, 0)
        assertEquals(LinkPing.Action.NONE, p.tick(500))
        assertEquals(LinkPing.Action.NONE, p.tick(999))
        assertEquals(LinkPing.Action.SEND, p.tick(1000))
    }

    @Test fun matchesAnswersByTimestampAndMeasuresRtt() {
        val p = LinkPing(failFast = false)
        p.sendAt(1, 0)
        p.sendAt(2, 1000)
        assertEquals(40L, p.onResponse(2, 1040))
        assertEquals(-1L, p.onResponse(99, 1050))
        assertTrue(p.isArmed)
    }

    @Test fun neverFiresBeforeTheFirstAnswer() {
        val p = LinkPing(failFast = true)
        p.sendAt(1, 0)
        for (t in 250..20_000 step 250) assertNotEquals(LinkPing.Action.TIMEOUT, p.tick(t.toLong()))
        assertFalse(p.isArmed)
    }

    @Test fun firesAtThreeSecondsAfterArming() {
        val p = LinkPing(failFast = true)
        p.sendAt(1, 0)
        p.onResponse(1, 20)
        p.sendAt(2, 1000) // never answered
        assertEquals(LinkPing.Action.NONE, p.tick(1500))
        assertEquals(LinkPing.Action.SEND, p.tick(2000)); p.onSent(3, 2000)
        assertEquals("2.9 s after the unanswered ping", LinkPing.Action.NONE, p.tick(3900).let { if (it == LinkPing.Action.SEND) { p.onSent(4, 3900); LinkPing.Action.NONE } else it })
        assertEquals(LinkPing.Action.TIMEOUT, p.tick(4000))
        assertEquals("fires once", true, p.tick(4250) != LinkPing.Action.TIMEOUT)
    }

    @Test fun doesNotFireAt2900ms() {
        val p = LinkPing(failFast = true)
        p.sendAt(1, 0)
        p.onResponse(1, 10)
        p.sendAt(2, 1000)
        assertNotEquals(LinkPing.Action.TIMEOUT, p.tick(3999))
        assertEquals(LinkPing.Action.TIMEOUT, p.tick(4000))
    }

    @Test fun anAnswerResetsTheClock() {
        val p = LinkPing(failFast = true)
        p.sendAt(1, 0); p.onResponse(1, 10)
        p.sendAt(2, 1000)
        p.tick(3000)
        p.onResponse(2, 3500) // late but answered: the stale ping is settled
        p.sendAt(3, 4000)
        assertNotEquals(LinkPing.Action.TIMEOUT, p.tick(6900))
        assertEquals(LinkPing.Action.TIMEOUT, p.tick(7000))
    }

    @Test fun measuringOnlyCountsWouldTimeoutAndNeverFires() {
        val p = LinkPing(failFast = false)
        p.sendAt(1, 0); p.onResponse(1, 10)
        p.sendAt(2, 1000)
        var t = 1250L
        while (t <= 9000) { if (p.tick(t) == LinkPing.Action.SEND) p.onSent(t, t); assertNotEquals(LinkPing.Action.TIMEOUT, p.tick(t)); t += 250 }
        val line = p.summary(9000)
        assertNotNull(line)
        assertTrue(line!!, line.contains("would-timeout=1"))
        assertTrue(line, line.contains("fired=0"))
    }

    @Test fun summaryReportsPercentilesAndGaps() {
        val p = LinkPing(failFast = false)
        var t = 0L
        for (i in 1..5) {
            p.sendAt(i.toLong(), t)
            p.onResponse(i.toLong(), t + 10L * i)
            t += 1000
        }
        p.tick(t)
        assertNull(p.summary(4000))
        assertEquals(
            "ping window 5.0s sent=5 answered=5 unanswered=0 rtt p50=30 p95=40 max=50 ms gap-max=1010 ms would-timeout=0 fired=0",
            p.summary(5000))
    }

    @Test fun fireLineNamesGapRttAndCounts() {
        val p = LinkPing(failFast = true)
        p.sendAt(1, 0); p.onResponse(1, 25)
        p.sendAt(2, 1000)
        assertEquals("ping failfast fired gap=3975ms last-rtt=25ms sent=2 answered=1 timeout=3000ms", p.fireLine(4000))
    }

    private fun assertNotEquals(a: Any?, b: Any?) = org.junit.Assert.assertNotEquals(a, b)
    private fun assertNotEquals(m: String, a: Any?, b: Any?) = org.junit.Assert.assertNotEquals(m, a, b)

    @Test fun failFastNeedsTheExperimentAndAWirelessLink() {
        val on = setOf(com.andrerinas.openheadunit.HostIntegration.EXPERIMENT_PING_FAILFAST)
        assertEquals(true, LinkPing.failFastWanted(wireless = true, experiments = on))
        assertEquals("a cable never ends on a silent ping", false, LinkPing.failFastWanted(wireless = false, experiments = on))
        assertEquals("off unless the experiment is on", false, LinkPing.failFastWanted(wireless = true, experiments = emptySet()))
    }
}

class LinkPingWantedTest {
    private val on = setOf(com.andrerinas.openheadunit.HostIntegration.EXPERIMENT_PING_FAILFAST)

    @Test fun usbNeverPings() {
        assertFalse(LinkPing.pingWanted(wireless = false, measure = true, experiments = on))
        assertFalse(LinkPing.pingWanted(wireless = false, measure = false, experiments = on))
    }

    @Test fun releaseWithTheExperimentOffNeverPings() {
        assertFalse(LinkPing.pingWanted(wireless = true, measure = false, experiments = emptySet()))
    }

    @Test fun wirelessPingsWithTheExperimentOrInAMeasuringBuild() {
        assertTrue(LinkPing.pingWanted(wireless = true, measure = false, experiments = on))
        assertTrue(LinkPing.pingWanted(wireless = true, measure = true, experiments = emptySet()))
    }

    @Test fun aMeasuringBuildPingsButOnlyTheExperimentEndsTheSession() {
        assertFalse(LinkPing.failFastWanted(wireless = true, experiments = emptySet()))
    }
}

class LinkPingDriverTest {
    private var now = 0L
    private val sent = mutableListOf<Long>()
    private val lines = mutableListOf<String>()
    private var timeouts = 0

    private fun driver(failFast: Boolean, send: (Long) -> Unit = { sent += it }) =
        LinkPingDriver(LinkPing(failFast), { now }, send, { lines += it }, { timeouts++ })

    private fun run(d: LinkPingDriver, untilMs: Long): Boolean {
        while (now < untilMs) { if (!d.tick()) return false; now += 250 }
        return true
    }

    @Test fun firesWhileTheSendPathIsBlocked() {
        // The send path: a single thread stuck in a write that does not return until released.
        val release = java.util.concurrent.CountDownLatch(1)
        val writer = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            writer.execute { release.await() }
            val d = driver(failFast = true) { ts -> sent += ts; writer.execute { } }
            d.tick(); d.onResponse(1) // armed: the phone answered once
            now = 250
            assertFalse("the timer stops once it fired", run(d, 10_000))
            assertEquals(1, timeouts)
            assertTrue(lines.any { it.startsWith("ping failfast fired") })
            assertTrue("fired within 4.25 s of the first unanswered ping", now <= 6_000)
        } finally {
            release.countDown()
            writer.shutdownNow()
        }
    }

    @Test fun neverFiresWithoutTheExperiment() {
        val d = driver(failFast = false)
        d.tick(); d.onResponse(1)
        assertTrue(run(d, 30_000))
        assertEquals(0, timeouts)
    }

    @Test fun aHealthyLinkNeverFires() {
        val d = driver(failFast = true)
        var next = 0
        while (now < 20_000) {
            assertTrue(d.tick())
            if (sent.size > next) d.onResponse(sent[next++])
            now += 250
        }
        assertEquals(0, timeouts)
    }
}
