package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.media.RtpReorderQueue.Placement
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class RtpReorderQueueTest {
    private data class Packet(val sequence: Int, val sample: Int)

    private fun queue(capacity: Int = 192) = RtpReorderQueue<Packet>(capacity, Packet::sequence, Packet::sample)

    /** AAC-LC: 1024 samples per packet. */
    private fun packet(sequence: Int, base: Long = 0L) =
        Packet(sequence and 0xffff, (base + sequence.toLong() * 1024).toInt())

    private fun RtpReorderQueue<Packet>.drain(): List<Int> = generateSequence { poll() }.map { it.sequence }.toList()

    @Test fun packetsInOrderPassUnchanged() {
        val queue = queue()
        (100 until 120).forEach { assertEquals(Placement.APPENDED, queue.insert(packet(it))) }
        assertEquals((100 until 120).toList(), queue.drain())
    }

    @Test fun aPacketUpToSevenBehindGoesBackToItsPlace() {
        for (behind in 1..7) {
            val queue = queue()
            val arrival = (0..20).toMutableList().apply { add(5 + behind, removeAt(5)) }
            val placements = arrival.map { queue.insert(packet(it)) }
            assertEquals("behind=$behind", 1, placements.count { it == Placement.REORDERED })
            assertEquals("behind=$behind", (0..20).toList(), queue.drain())
        }
    }

    @Test fun severalLatePacketsInOneBurstAreAllRestored() {
        val queue = queue()
        listOf(0, 1, 4, 2, 6, 3, 5, 9, 7, 8, 10).forEach { queue.insert(packet(it)) }
        assertEquals((0..10).toList(), queue.drain())
    }

    @Test fun aLatePacketWhoseNextWasAlreadyTakenIsDroppedNotPlayed() {
        val queue = queue()
        listOf(1, 3, 4).forEach { queue.insert(packet(it)) }
        assertEquals(1, queue.poll()!!.sequence)
        assertEquals(3, queue.poll()!!.sequence)
        assertEquals(Placement.LATE, queue.insert(packet(2)))
        assertEquals(listOf(4), queue.drain())
    }

    @Test fun aLatePacketGoesFirstWhileItsNextIsStillQueued() {
        val queue = queue()
        listOf(1, 3).forEach { queue.insert(packet(it)) }
        assertEquals(1, queue.poll()!!.sequence)
        assertEquals(Placement.REORDERED, queue.insert(packet(2)))
        assertEquals(listOf(2, 3), queue.drain())
    }

    @Test fun packetsSkippedFromTheHeadCountAsTaken() {
        // MediaPacketLagGuard discards stale packets with poll(); their places are gone too.
        val queue = queue()
        listOf(1, 2, 4).forEach { queue.insert(packet(it)) }
        queue.poll()
        queue.poll()
        assertEquals(Placement.REORDERED, queue.insert(packet(3)))
        queue.poll()
        assertEquals(Placement.LATE, queue.insert(packet(2)))
    }

    @Test fun duplicatesAreDroppedQueuedOrTaken() {
        val queue = queue()
        listOf(5, 6, 7).forEach { queue.insert(packet(it)) }
        assertEquals(Placement.LATE, queue.insert(packet(7)))
        assertEquals(Placement.LATE, queue.insert(packet(6)))
        assertEquals(5, queue.poll()!!.sequence)
        assertEquals(Placement.LATE, queue.insert(packet(5)))
        assertEquals(listOf(6, 7), queue.drain())
    }

    @Test fun sequenceAndTimestampWrapKeepTheOrder() {
        val queue = queue()
        val base = 0xffff_f000L - 65_533L * 1024
        listOf(65_533, 65_534, 65_536, 65_535, 65_538, 65_537).forEach {
            assertNotEquals(Placement.LATE, queue.insert(packet(it, base)))
        }
        assertEquals(listOf(65_533, 65_534, 65_535, 0, 1, 2), queue.drain())
        assertEquals(Placement.LATE, queue.insert(packet(65_535, base)))
    }

    @Test fun theTimestampOrdersPacketsWithTheSameSequence() {
        val queue = queue()
        listOf(0, 2048, 1024, 3072).forEach { queue.insert(Packet(0, it)) }
        assertEquals(listOf(0, 1024, 2048, 3072), generateSequence { queue.poll() }.map { it.sample }.toList())
        assertEquals(Placement.LATE, queue.insert(Packet(0, 3072)))
    }

    @Test fun aRestartedSequenceIsNeverDroppedAsLate() {
        val queue = queue()
        (1000..1010).forEach { queue.insert(packet(it)) }
        queue.drain()
        assertEquals(Placement.LATE, queue.insert(packet(1005)))
        queue.restartSequence()
        (1001..1003).forEach { assertEquals(Placement.APPENDED, queue.insert(packet(it))) }
        assertEquals(listOf(1001, 1002, 1003), queue.drain())
    }

    @Test fun aJumpFarBackStartsANewSequence() {
        val queue = queue()
        (40_000..40_005).forEach { queue.insert(packet(it)) }
        queue.drain()
        (39_000..39_002).forEach { assertEquals(Placement.APPENDED, queue.insert(packet(it))) }
        assertEquals(Placement.REORDERED, queue.insert(packet(38_999)))
        assertEquals(listOf(38_999, 39_000, 39_001, 39_002), queue.drain())
    }

    @Test fun aTimestampAheadOfASequenceBehindIsANewSequence() {
        val queue = queue()
        (10..12).forEach { queue.insert(packet(it)) }
        queue.drain()
        assertEquals(Placement.APPENDED, queue.insert(Packet(11, 100_000)))
    }

    @Test fun aPacketBeforeANewSequenceIsNotOrderedAgainstTheOldOne() {
        val queue = queue()
        (500..502).forEach { queue.insert(packet(it)) }
        queue.restartSequence()
        listOf(11, 10).forEach { queue.insert(packet(it)) }
        assertEquals(listOf(500, 501, 502, 10, 11), queue.drain())
    }

    @Test fun aFullQueueRefusesEveryArrivingPacket() {
        val queue = queue(capacity = 3)
        listOf(1, 3, 4).forEach { queue.insert(packet(it)) }
        assertEquals(Placement.FULL, queue.insert(packet(5)))
        assertEquals(Placement.FULL, queue.insert(packet(2)))
        assertEquals(0, queue.remainingCapacity())
        assertEquals(listOf(1, 3, 4), queue.drain())
    }

    @Test fun packetsWithoutASequenceKeepTheirArrivalOrder() {
        val queue = queue()
        listOf(3, 1, 2).forEach { assertEquals(Placement.APPENDED, queue.insert(Packet(RtpReorderQueue.NO_SEQUENCE, it))) }
        assertEquals(listOf(3, 1, 2), generateSequence { queue.poll() }.map { it.sample }.toList())
    }

    @Test fun rtpSequenceReadsHeaderBytesTwoAndThree() {
        val rtp = ByteArray(12).apply { this[2] = 0xab.toByte(); this[3] = 0xcd.toByte() }
        assertEquals(0xabcd, RtpReorderQueue.rtpSequence(rtp))
        assertEquals(RtpReorderQueue.NO_SEQUENCE, RtpReorderQueue.rtpSequence(ByteArray(4)))
    }

    @Test fun pollWaitsForAPacketAndTimesOutWithoutOne() {
        val queue = queue()
        assertNull(queue.poll(1, TimeUnit.MILLISECONDS))
        val waiting = CountDownLatch(1)
        var taken: Packet? = null
        val consumer = Thread {
            waiting.countDown()
            taken = queue.poll(5, TimeUnit.SECONDS)
        }.apply { start() }
        waiting.await()
        queue.insert(packet(7))
        consumer.join(5_000)
        assertFalse(consumer.isAlive)
        assertEquals(7, taken?.sequence)
    }

    @Test fun aConcurrentDecoderNeverPlaysAPacketOutOfOrder() {
        val queue = queue()
        val total = 20_000
        // Every eighth packet arrives after the next one to five packets.
        val arrival = (0 until total).toMutableList()
        for (start in 0 until total - 8 step 8) arrival.add(start + 1 + start / 8 % 5, arrival.removeAt(start))
        val taken = mutableListOf<Int>()
        val produced = AtomicBoolean(false)
        val decoder = Thread {
            while (true) {
                val packet = queue.poll(1, TimeUnit.MILLISECONDS) ?: if (produced.get() && queue.isEmpty()) break else continue
                taken += packet.sample / 1024
            }
        }.apply { start() }
        var late = 0
        var reordered = 0
        for ((index, sequence) in arrival.withIndex()) {
            while (queue.remainingCapacity() == 0) Thread.yield()
            when (queue.insert(packet(sequence))) {
                Placement.LATE -> late++
                Placement.REORDERED -> reordered++
                else -> Unit
            }
            if (index % 64 == 0) Thread.yield()
        }
        produced.set(true)
        decoder.join(10_000)
        assertTrue("nothing was reordered", reordered > 0)
        assertFalse(decoder.isAlive)
        assertEquals(taken.sorted(), taken)
        assertEquals(taken.distinct().size, taken.size)
        assertEquals(total, taken.size + late)
    }

    // CarLink: #97 the wait at a hole for the packets the iPhone sends again.
    private class Clock(var nanos: Long = 1_000_000_000L)

    private fun waitingQueue(clock: Clock) =
        RtpReorderQueue<Packet>(192, Packet::sequence, Packet::sample) { clock.nanos }.apply {
            holeWaitNanos = TimeUnit.MILLISECONDS.toNanos(300)
            holeAwaited = { _, _ -> true }
        }

    @Test fun aHoleNothingWasAskedForIsSkippedAtOnce() {
        val queue = waitingQueue(Clock())
        var asked = setOf(6)
        queue.holeAwaited = { after, before -> asked.any { it > after && it < before } }
        listOf(0, 3, 4, 7).forEach { queue.insert(packet(it)) } // 1 and 2 were dropped here, 5 and 6 on Wi-Fi
        assertEquals(listOf(0, 3, 4), generateSequence { queue.poll(0, TimeUnit.MILLISECONDS) }.map { it.sequence }.toList())
        asked = emptySet() // 6 is no longer awaited (it fell far behind)
        assertEquals(7, queue.poll(0, TimeUnit.MILLISECONDS)?.sequence)
    }

    @Test fun aPacketAfterAHoleWaitsForTheResentPackets() {
        val clock = Clock()
        val queue = waitingQueue(clock)
        listOf(0, 1, 5, 6).forEach { queue.insert(packet(it)) }
        assertEquals(0, queue.poll(0, TimeUnit.MILLISECONDS)?.sequence)
        assertEquals(1, queue.poll(0, TimeUnit.MILLISECONDS)?.sequence)
        assertNull(queue.poll(0, TimeUnit.MILLISECONDS))
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(100)
        assertNull(queue.poll(0, TimeUnit.MILLISECONDS))
        listOf(3, 2, 4).forEach { assertEquals(Placement.REORDERED, queue.insert(packet(it))) }
        assertEquals((2..6).toList(), generateSequence { queue.poll(0, TimeUnit.MILLISECONDS) }.map { it.sequence }.toList())
    }

    @Test fun aHoleNobodyFillsIsSkippedAfterTheWait() {
        val clock = Clock()
        val queue = waitingQueue(clock)
        listOf(0, 4, 5).forEach { queue.insert(packet(it)) }
        assertEquals(0, queue.poll(0, TimeUnit.MILLISECONDS)?.sequence)
        assertNull(queue.poll(0, TimeUnit.MILLISECONDS))
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(299)
        assertNull(queue.poll(0, TimeUnit.MILLISECONDS))
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(1)
        assertEquals(4, queue.poll(0, TimeUnit.MILLISECONDS)?.sequence)
        // The packets after the hole follow at once; one resent now is too late.
        assertEquals(5, queue.poll(0, TimeUnit.MILLISECONDS)?.sequence)
        assertEquals(Placement.LATE, queue.insert(packet(2)))
    }

    @Test fun aPartlyFilledHoleDoesNotStartTheWaitAgain() {
        val clock = Clock()
        val queue = waitingQueue(clock)
        listOf(0, 5).forEach { queue.insert(packet(it)) }
        assertEquals(0, queue.poll(0, TimeUnit.MILLISECONDS)?.sequence)
        assertNull(queue.poll(0, TimeUnit.MILLISECONDS))
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(200)
        listOf(2, 3, 4).forEach { queue.insert(packet(it)) } // 1 never comes back
        assertNull(queue.poll(0, TimeUnit.MILLISECONDS))
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(100)
        assertEquals((2..5).toList(), generateSequence { queue.poll(0, TimeUnit.MILLISECONDS) }.map { it.sequence }.toList())
    }

    /** As AudioResendTracker: [asked] until a packet goes into the queue. */
    private fun askingQueue(clock: Clock, asked: MutableSet<Int>) = waitingQueue(clock).apply {
        holeAwaited = { after, before -> asked.any { ((it - after) and 0xffff) in 1 until ((before - after) and 0xffff) } }
    }

    private fun RtpReorderQueue<Packet>.answer(asked: MutableSet<Int>, vararg sequences: Int) =
        sequences.forEach { asked -= it; assertEquals(Placement.REORDERED, insert(packet(it))) }

    private fun RtpReorderQueue<Packet>.ready(): List<Int> =
        generateSequence { poll(0, TimeUnit.MILLISECONDS) }.map { it.sequence }.toList()

    @Test fun answersForEveryOtherPacketShareOneWait() { // #172 review: was 300 ms per hole, 2 s in all
        val clock = Clock()
        val asked = (10..19).toMutableSet()
        val queue = askingQueue(clock, asked)
        ((0..9) + 20).forEach { queue.insert(packet(it)) }
        assertEquals((0..9).toList(), queue.ready())
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(150)
        queue.answer(asked, 11, 13, 15, 17, 19)
        assertEquals(emptyList<Int>(), queue.ready())
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(150)
        assertEquals(listOf(11, 13, 15, 17, 19, 20), queue.ready())
    }

    @Test fun answersAcrossTheSequenceWrapShareOneWait() { // #181 review
        val clock = Clock()
        val asked = ((65_530..65_535) + (0..3)).toMutableSet()
        val queue = askingQueue(clock, asked)
        ((65_520..65_529) + 65_540).forEach { queue.insert(packet(it)) } // 65540 goes out as 4
        assertEquals((65_520..65_529).toList(), queue.ready())
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(150)
        queue.answer(asked, 65_531, 65_533, 65_535, 1, 3)
        assertEquals(emptyList<Int>(), queue.ready())
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(150)
        assertEquals(listOf(65_531, 65_533, 65_535, 1, 3, 4), queue.ready())
    }

    @Test fun aRunAnsweredInPartWaitsOnceForTheRest() {
        val clock = Clock()
        val asked = (10..19).toMutableSet()
        val queue = askingQueue(clock, asked)
        ((0..9) + 20).forEach { queue.insert(packet(it)) }
        assertEquals((0..9).toList(), queue.ready())
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(100)
        queue.answer(asked, 10, 11, 12, 13, 14)
        assertEquals((10..14).toList(), queue.ready())
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(199)
        assertEquals(emptyList<Int>(), queue.ready())
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(1)
        assertEquals(listOf(20), queue.ready())
    }

    @Test fun aLaterLossGetsItsOwnWaitOnceTheFirstIsAnswered() {
        val clock = Clock()
        val asked = mutableSetOf(3, 4)
        val queue = askingQueue(clock, asked)
        listOf(0, 1, 2, 5).forEach { queue.insert(packet(it)) }
        assertEquals(listOf(0, 1, 2), queue.ready())
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(250)
        queue.answer(asked, 3, 4)
        assertEquals(listOf(3, 4, 5), queue.ready())
        asked += setOf(7, 8)
        listOf(6, 9).forEach { queue.insert(packet(it)) }
        assertEquals(listOf(6), queue.ready())
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(299)
        assertEquals(emptyList<Int>(), queue.ready())
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(1)
        assertEquals(listOf(9), queue.ready())
    }

    @Test fun aSecondLossQueuedDuringTheFirstWaitGetsItsOwnWait() { // #181 review
        val clock = Clock()
        val asked = ((10..19) + (25..27)).toMutableSet()
        val queue = askingQueue(clock, asked)
        ((0..9) + (20..24) + 28).forEach { queue.insert(packet(it)) }
        assertEquals((0..9).toList(), queue.ready())
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(299)
        assertEquals(emptyList<Int>(), queue.ready())
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(1)
        assertEquals("the first loss waited its 300 ms", (20..24).toList(), queue.ready())
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(299)
        assertEquals("25..27 get a wait of their own", emptyList<Int>(), queue.ready())
        clock.nanos += TimeUnit.MILLISECONDS.toNanos(1)
        assertEquals(listOf(28), queue.ready())
    }

    @Test fun musicWaitsAtAHoleOnlyForWhatTheBufferCanSpare() {
        assertEquals(300L, RtpReorderQueue.resendHoleWaitMillis(bufferMillis = 1000))
        assertEquals(200L, RtpReorderQueue.resendHoleWaitMillis(bufferMillis = 500))
        assertEquals(0L, RtpReorderQueue.resendHoleWaitMillis(bufferMillis = 300))
        assertEquals(0L, RtpReorderQueue.resendHoleWaitMillis(bufferMillis = 100))
    }

    @Test fun withoutTheWaitAPacketAfterAHoleIsTakenAtOnce() {
        val queue = queue()
        listOf(0, 4).forEach { queue.insert(packet(it)) }
        assertEquals(0, queue.poll(0, TimeUnit.MILLISECONDS)?.sequence)
        assertEquals(4, queue.poll(0, TimeUnit.MILLISECONDS)?.sequence)
    }

    @Test fun theFirstPacketOfARunDoesNotWait() {
        val clock = Clock()
        val queue = waitingQueue(clock)
        queue.insert(packet(7))
        assertEquals(7, queue.poll(0, TimeUnit.MILLISECONDS)?.sequence)
        queue.restartSequence()
        queue.insert(packet(40))
        assertEquals(40, queue.poll(0, TimeUnit.MILLISECONDS)?.sequence)
    }

    @Test fun aWaitingPollWakesWhenTheResentPacketArrives() {
        val queue = RtpReorderQueue<Packet>(192, Packet::sequence, Packet::sample).apply {
            holeWaitNanos = TimeUnit.SECONDS.toNanos(5)
            holeAwaited = { _, _ -> true }
        }
        listOf(0, 2).forEach { queue.insert(packet(it)) }
        assertEquals(0, queue.poll(0, TimeUnit.MILLISECONDS)?.sequence)
        val started = CountDownLatch(1)
        Thread { started.await(); Thread.sleep(50); queue.insert(packet(1)) }.start()
        started.countDown()
        val began = System.nanoTime()
        assertEquals(1, queue.poll(2, TimeUnit.SECONDS)?.sequence)
        assertTrue(System.nanoTime() - began < TimeUnit.SECONDS.toNanos(1))
    }
}
