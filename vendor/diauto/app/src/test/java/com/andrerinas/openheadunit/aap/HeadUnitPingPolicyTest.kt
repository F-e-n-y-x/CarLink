package com.andrerinas.openheadunit.aap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadUnitPingPolicyTest {
    @Test fun onlyASocketSessionPings() {
        assertTrue(HeadUnitPingPolicy.appliesTo(isSocket = true))
        assertFalse(HeadUnitPingPolicy.appliesTo(isSocket = false))
    }

    @Test fun threePingsFitInsideTheReadTimeout() {
        assertEquals(3L, 15_000L / HeadUnitPingPolicy.INTERVAL_MS)
    }

    @Test fun aReplyClearsTheUnansweredCountAndMeasuresTheRoundTrip() {
        val p = HeadUnitPingPolicy().apply { reset(0) }
        val t1 = p.onSent(5_000)
        p.onSent(10_000)
        assertEquals(2, p.pingsUnanswered())
        p.onReply(t1, 5_040)
        assertEquals(0, p.pingsUnanswered())
        assertNull(p.summaryIfDue(59_999))
        assertEquals("head unit pings sent=2 answered=1 lastRttMs=40", p.summaryIfDue(60_000))
        assertNull("once a minute", p.summaryIfDue(60_001))
    }

    @Test fun aForeignTimestampCountsAsAnAnswerWithoutARoundTrip() {
        val p = HeadUnitPingPolicy().apply { reset(0) }
        p.onSent(5_000)
        p.onReply(echoedTimestamp = 123_456_789_000L, nowMs = 5_050)
        assertEquals("head unit pings sent=1 answered=1 lastRttMs=none", p.summaryIfDue(60_000))
    }

    @Test fun theTimeoutDetailSaysHowManyWentUnansweredAndHowOldTheLastMessageIs() {
        val p = HeadUnitPingPolicy().apply { reset(0) }
        repeat(3) { p.onSent(5_000L * (it + 1)) }
        assertEquals("pingsUnanswered=3;lastMessageAgeMs=15001", p.timeoutDetail(15_001))
        assertEquals("pingsUnanswered=3;lastMessageAgeMs=none", p.timeoutDetail(null))
    }

    @Test fun aNewSessionStartsFromZero() {
        val p = HeadUnitPingPolicy().apply { reset(0) }
        p.onSent(5_000)
        p.reset(100_000)
        assertEquals(0, p.pingsUnanswered())
        assertNull(p.summaryIfDue(159_999))
        assertEquals("head unit pings sent=0 answered=0 lastRttMs=none", p.summaryIfDue(160_000))
    }
}
