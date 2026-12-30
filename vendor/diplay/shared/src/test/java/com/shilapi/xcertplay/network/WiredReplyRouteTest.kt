package com.shilapi.xcertplay.network

import com.shilapi.xcertplay.network.WiredReplyRoute.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CarLink: #175, when a wired attempt on Android 7.1 gets the root route. */
class WiredReplyRouteTest {
    private class FakeOps : WiredReplyRoute.Ops {
        var nowMillis = 0L
        var synsAt = listOf<Long>()
        var acceptedAt: Long? = null
        var endsAt = Long.MAX_VALUE
        var rootWorks = false
        var rootCalls = 0
        val lines = mutableListOf<String>()

        override fun nanoTime() = nowMillis * 1_000_000
        override fun sleep(millis: Long) { nowMillis += millis }
        override fun current() = nowMillis < endsAt
        override fun accepted() = acceptedAt?.let { nowMillis >= it } == true
        override fun connectionAttemptSince(nanos: Long) = synsAt.any { it in nanos / 1_000_000..nowMillis }
        override fun addRootRoute(): Boolean { rootCalls++; return rootWorks }
        override fun log(line: String) { lines += line }
    }

    private fun run(rootFirst: Boolean = false, setUp: FakeOps.() -> Unit): Pair<Outcome, FakeOps> {
        val ops = FakeOps().apply(setUp)
        return WiredReplyRoute(ops).run(rootFirst) to ops
    }

    @Test fun aConnectionThatIsAnsweredNeverUsesRoot() {
        val (outcome, ops) = run { synsAt = listOf(700); acceptedAt = 705; rootWorks = true }
        assertEquals(Outcome.ACCEPTED, outcome)
        assertEquals(0, ops.rootCalls)
    }

    @Test fun anUnansweredConnectionGetsTheRouteBeforeTheIphonesNextTry() {
        // The reporter's log: SYNs 0.6 s and 1.6 s after the tunnel came up.
        val (outcome, ops) = run { synsAt = listOf(640, 1640); rootWorks = true }
        assertEquals(Outcome.ROOT_ROUTE, outcome)
        assertEquals(1, ops.rootCalls)
        assertTrue(ops.nowMillis < 1640)
    }

    @Test fun withoutRootTheReportSaysWhy() {
        val (outcome, ops) = run { synsAt = listOf(700) }
        assertEquals(Outcome.UNANSWERED, outcome)
        assertTrue(ops.lines.single().contains("no root route"))
    }

    @Test fun aSilentIphoneNeverCausesTheRootRoute() {
        val (outcome, ops) = run { rootWorks = true }
        assertEquals(Outcome.NO_ATTEMPT, outcome)
        assertEquals(0, ops.rootCalls)
    }

    @Test fun stopsWhenTheAttachmentEnds() {
        val (outcome, ops) = run { synsAt = listOf(700); endsAt = 900; rootWorks = true }
        assertEquals(Outcome.ENDED, outcome)
        assertEquals(0, ops.rootCalls)
    }

    @Test fun aUnitThatNeededTheRouteGetsItAtOnce() {
        val (outcome, ops) = run(rootFirst = true) { rootWorks = true }
        assertEquals(Outcome.ROOT_ROUTE, outcome)
        assertEquals(0L, ops.nowMillis)
    }

    @Test fun onlyAndroid71() {
        assertTrue(WiredReplyRoute.applies(25))
        assertFalse(WiredReplyRoute.applies(26))
    }
}
