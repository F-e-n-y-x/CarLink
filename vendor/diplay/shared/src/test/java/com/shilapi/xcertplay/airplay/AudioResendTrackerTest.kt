package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// CarLink: #97
class AudioResendTrackerTest {
    private fun wire(sequence: Int, head0: Int = 0x80, head1: Int = 0x60) = ByteArray(40).also {
        it[0] = head0.toByte()
        it[1] = head1.toByte()
        it[2] = (sequence shr 8).toByte()
        it[3] = sequence.toByte()
        it[39] = 7
    }

    private fun reply(sequence: Int): ByteArray {
        val packet = wire(sequence, 0, 0)
        return byteArrayOf(0x80.toByte(), 0xD6.toByte(), (sequence shr 8).toByte(), sequence.toByte()) + packet
    }

    @Test fun aRequestNamesTheFirstMissingPacketAndHowMany() {
        assertArrayEquals(
            byteArrayOf(0x80.toByte(), 0xD5.toByte(), 0, 1, 0xff.toByte(), 0xfe.toByte(), 0, 3),
            AudioResendTracker.request(0xfffe, 3),
        )
    }

    @Test fun answersAreLookedForOnlyForAWhileAfterTheLastRequest() { // #172 review
        val tracker = AudioResendTracker()
        tracker.onArrived(wire(1))
        assertFalse("no hole", tracker.expectsAnswers(0))
        tracker.onArrived(wire(4))
        assertTrue("not asked yet", tracker.expectsAnswers(0))
        tracker.due(1_000)
        assertTrue(tracker.expectsAnswers(1_000 + AudioResendTracker.ANSWER_MILLIS - 1))
        assertFalse("the music stopped with its holes", tracker.expectsAnswers(1_000 + AudioResendTracker.ANSWER_MILLIS))
        tracker.due(1_100)
        assertTrue("asked again", tracker.expectsAnswers(1_000 + AudioResendTracker.ANSWER_MILLIS))
        assertNotNull(tracker.takeResent(reply(2)))
        assertNotNull(tracker.takeResent(reply(3)))
        assertTrue("answered but not played in yet: the read keeps looking", tracker.expectsAnswers(1_100))
        tracker.delivered(2)
        tracker.delivered(3)
        assertFalse("all answered", tracker.expectsAnswers(1_100))
    }

    @Test fun anAnswerTakenAfterTheReadLookedStillWakesTheRead() { // #181 review
        val tracker = AudioResendTracker()
        tracker.onArrived(wire(1))
        tracker.onArrived(wire(3))
        tracker.due(1_000)
        // The read loop found nothing resent yet; then the control thread takes the last answer.
        assertNotNull(tracker.takeResent(reply(2)))
        assertTrue("its answer still has to go through the read", tracker.expectsAnswers(1_000 + AudioResendTracker.ANSWER_MILLIS))
        tracker.delivered(2)
        assertFalse(tracker.expectsAnswers(1_000))
    }

    @Test fun aLateFirstCopyDoesNotKeepThePausedReadAwake() {
        val tracker = AudioResendTracker()
        tracker.onArrived(wire(1))
        tracker.onArrived(wire(3))
        tracker.due(1_000)
        tracker.onArrived(wire(2)) // the first copy came late, the stream then pauses
        assertFalse(tracker.expectsAnswers(1_000 + AudioResendTracker.ANSWER_MILLIS))
    }

    @Test fun nothingIsAskedWithoutAGap() {
        val tracker = AudioResendTracker()
        listOf(7, 8, 9).forEach { tracker.onArrived(wire(it)) }
        assertTrue(tracker.due(0).isEmpty())
    }

    @Test fun aGapIsAskedForAtOnceThenAgainUntilTheTriesRunOut() {
        val tracker = AudioResendTracker()
        tracker.onArrived(wire(65534))
        tracker.onArrived(wire(2)) // 65535, 0, 1 missing across the wrap
        assertEquals(listOf(65535 to 3), tracker.due(1_000))
        assertTrue(tracker.due(1_050).isEmpty())
        assertEquals(listOf(65535 to 3), tracker.due(1_100))
        assertEquals(listOf(65535 to 3), tracker.due(1_200))
        assertTrue(tracker.due(1_300).isEmpty())
        assertEquals("lost=3 asked=3 recovered=0 requests=3 unused=0", tracker.summary())
    }

    @Test fun anAnswerGetsTheStreamHeaderBackAndIsNotAskedForAgain() {
        val tracker = AudioResendTracker()
        tracker.onArrived(wire(1))
        tracker.onArrived(wire(4))
        assertEquals(listOf(2 to 2), tracker.due(0))
        val packet = tracker.takeResent(reply(3))
        assertNotNull(packet)
        assertEquals(0x80, packet!![0].toInt() and 0xff)
        assertEquals(0x60, packet[1].toInt())
        assertEquals(3, AudioResendTracker.sequenceOf(packet))
        assertEquals(listOf(2 to 1), tracker.due(100))
        assertNull("a second copy is not used", tracker.takeResent(reply(3)))
        assertTrue(tracker.summary().contains("recovered=1"))
    }

    @Test fun aPacketThatArrivedLateByItselfIsNotAskedFor() {
        val tracker = AudioResendTracker()
        tracker.onArrived(wire(1))
        tracker.onArrived(wire(3))
        tracker.onArrived(wire(2))
        assertTrue(tracker.due(0).isEmpty())
    }

    @Test fun onlyTheNewestPacketsOfALongRunAreAskedFor() {
        val tracker = AudioResendTracker()
        tracker.onArrived(wire(100))
        tracker.onArrived(wire(301))
        assertEquals(listOf(301 - AudioResendTracker.MAX_RUN to AudioResendTracker.MAX_RUN), tracker.due(0))
    }

    @Test fun aRestartedSequenceIsNotALoss() {
        val tracker = AudioResendTracker()
        tracker.onArrived(wire(100))
        tracker.onArrived(wire(20_000))
        assertTrue(tracker.due(0).isEmpty())
        assertEquals("lost=0 asked=0 recovered=0 requests=0 unused=0", tracker.summary())
    }

    @Test fun anAnswerTooFarBehindIsNotUsed() {
        val tracker = AudioResendTracker()
        tracker.onArrived(wire(10))
        tracker.onArrived(wire(13))
        tracker.due(0)
        tracker.onArrived(wire(13 + AudioResendTracker.MAX_BEHIND + 5))
        assertNull(tracker.takeResent(reply(11)))
    }

    @Test fun somethingElseOnTheControlPortIsIgnored() {
        val tracker = AudioResendTracker()
        tracker.onArrived(wire(1))
        tracker.onArrived(wire(3))
        val sync = reply(2).also { it[1] = 0xD4.toByte() }
        assertNull(tracker.takeResent(sync))
        assertNull(tracker.takeResent(byteArrayOf(0x80.toByte(), 0xD6.toByte())))
    }

    @Test fun aSequenceThatJumpedFarAheadIsFollowedAfterAFewPackets() {
        val tracker = AudioResendTracker()
        tracker.onArrived(wire(1000))
        (50000..50010).forEach { tracker.onArrived(wire(it)) } // more than half the range ahead reads as late
        assertTrue(tracker.due(0).isEmpty())
        tracker.onArrived(wire(50015))
        assertEquals(listOf(50011 to 4), tracker.due(0))
    }

    @Test fun aFewStrayPacketsFarBehindDoNotRestartTheSequence() {
        val tracker = AudioResendTracker()
        tracker.onArrived(wire(50000))
        listOf(40000, 40001, 40002).forEach { tracker.onArrived(wire(it)) }
        tracker.onArrived(wire(50002))
        assertEquals(listOf(50001 to 1), tracker.due(0))
    }

    @Test fun onlyAHoleThatWasAskedForIsWaitedForUntilItsPacketsAreIn() {
        val tracker = AudioResendTracker()
        tracker.onArrived(wire(65534))
        tracker.onArrived(wire(1)) // 65535 and 0 missing across the wrap
        tracker.due(0)
        assertTrue(tracker.awaits(65534, 1))
        assertFalse("nothing was lost there", tracker.awaits(1, 5))
        assertFalse("the neighbours are not in the hole", tracker.awaits(65533, 65535))
        assertNotNull(tracker.takeResent(reply(65535)))
        tracker.delivered(65535)
        assertTrue(tracker.awaits(65534, 1))
        assertNotNull(tracker.takeResent(reply(0)))
        assertTrue("here, but not with the player yet", tracker.awaits(65534, 1))
        assertTrue("and not asked for again", tracker.due(1_000).isEmpty())
        tracker.delivered(0)
        assertFalse(tracker.awaits(65534, 1))
    }

    @Test fun afterTheLastTryTheHoleIsStillAwaitedUntilItFallsFarBehind() {
        val tracker = AudioResendTracker()
        tracker.onArrived(wire(1))
        tracker.onArrived(wire(3))
        listOf(0L, 100L, 200L).forEach { assertEquals(listOf(2 to 1), tracker.due(it)) }
        assertTrue("not asked a fourth time", tracker.due(300).isEmpty())
        assertTrue("an answer may still come", tracker.awaits(1, 3))
        assertNotNull("and is used", tracker.takeResent(reply(2)))
        tracker.onArrived(wire(3 + AudioResendTracker.MAX_BEHIND + 1))
        assertFalse(tracker.awaits(1, 3))
    }

    /**
     * #97 drive 2026-12-21: a 36-packet hole was asked for at once, but reached the player only after the
     * packets before it had played; the tracker had stopped waiting at its third try, the player took the
     * packet after the hole, and the iPhone's answers were dropped as late.
     */
    @Test fun aSlowAnswerStillFillsAHoleThatReachesThePlayerAfterTheLastTry() {
        val tracker = AudioResendTracker()
        var nanos = 0L
        val queue = com.shilapi.xcertplay.media.RtpReorderQueue<ByteArray>(192,
            AudioResendTracker::sequenceOf, { AudioResendTracker.sequenceOf(it) * 1024 }) { nanos }.apply {
            holeWaitNanos = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(300)
            holeAwaited = tracker::awaits
        }
        fun arrive(sequence: Int) { tracker.onArrived(wire(sequence)); queue.insert(wire(sequence)) }
        fun take() = queue.poll(0, java.util.concurrent.TimeUnit.MILLISECONDS)?.let(AudioResendTracker::sequenceOf)
        (0..9).forEach(::arrive)
        arrive(46) // 10..45 lost
        listOf(0L, 100L, 200L, 300L).forEach { tracker.due(it) }
        nanos = 400_000_000L
        assertEquals((0..9).toList(), generateSequence(::take).take(10).toList())
        assertNull("waits at the hole", take())
        nanos = 450_000_000L
        (10..45).forEach { sequence ->
            assertNotNull(tracker.takeResent(reply(sequence)))
            assertEquals(com.shilapi.xcertplay.media.RtpReorderQueue.Placement.REORDERED, queue.insert(wire(sequence)))
            tracker.delivered(sequence)
        }
        assertEquals((10..46).toList(), generateSequence(::take).toList())
    }
}
