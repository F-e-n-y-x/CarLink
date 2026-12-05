package com.andrerinas.openheadunit.aap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class VideoAckLedgerTest {
    private var acks = 0
    private val lines = ArrayList<String>()
    private fun ledger(timeoutMs: Long = 1000, capacity: Int = 64) =
        VideoAckLedger(send = { acks++ }, log = { lines += it }, timeoutMs = timeoutMs, capacity = capacity)

    @Test fun aReleasedFramePaysOneMessage() {
        val l = ledger()
        l.onMessage(0); l.onMessage(10)
        assertEquals(0, acks)
        l.onOutput(80)
        assertEquals(1, acks)
        assertEquals(1, l.outstanding)
        l.onOutput(95)
        assertEquals(2, acks)
        assertEquals(0, l.outstanding)
    }

    @Test fun anOutputWithNothingOpenPaysNothing() {
        val l = ledger()
        l.onOutput(5)
        assertEquals(0, acks)
        l.onMessage(6)
        l.onOutput(7); l.onOutput(8)
        assertEquals("never more than was received", 1, acks)
    }

    @Test fun aConfigBufferOrADroppedFramePaysAtOnce() {
        val l = ledger()
        l.onMessage(0) // SPS/PPS, flagged as codec config: no output will come
        l.onNeverOutput()
        assertEquals(1, acks)
        assertEquals(0, l.outstanding)
        l.onNeverOutput() // nothing open: ignored
        assertEquals(1, acks)
    }

    @Test fun aDrainPaysEverythingInFlight() {
        val l = ledger()
        repeat(7) { l.onMessage(it.toLong()) }
        l.onOutput(10)
        l.drain() // decoder stopped: surface lost, restart, flush
        assertEquals(7, acks)
        assertEquals(0, l.outstanding)
        l.drain()
        assertEquals("a second drain has nothing to pay", 7, acks)
    }

    @Test fun theValveWaitsForTheTimeoutThenPaysOnlyWhatIsOld() {
        val l = ledger(timeoutMs = 1000)
        l.onMessage(0); l.onMessage(400); l.onMessage(900)
        assertEquals(0, l.expire(999))
        assertEquals(1, l.expire(1000))
        assertEquals(1, acks)
        assertEquals(2, l.expire(2000))
        assertEquals(3, acks)
        assertEquals(0, l.outstanding)
        assertEquals("a quiet ledger stays quiet", 0, l.expire(9000))
    }

    @Test fun theValveSaysWhatItFoundAndCountsASymptom() {
        val l = ledger()
        l.onMessage(0); l.onMessage(100)
        l.onOutput(50)
        l.expire(1500)
        assertEquals(1, lines.size)
        assertTrue(lines[0], lines[0].startsWith("flow valve acked=1 oldest=1400ms still-open=0 since-last-release=1450ms"))
        val summary = l.summary(5000)
        assertNotNull(summary)
        assertTrue(summary!!, "valve=1" in summary)
    }

    @Test fun aValveAckForAFrameThatThenComesOutIsHarmless() {
        val l = ledger()
        l.onMessage(0)
        l.expire(1000) // acked by the valve
        l.onOutput(1100) // the output turned up after all
        assertEquals("no second ack for the one credit", 1, acks)
        l.onMessage(1200)
        l.onOutput(1210)
        assertEquals(2, acks)
    }

    @Test fun aPhoneSendingPastTheWindowIsStillCounted() {
        val l = ledger(capacity = 4)
        repeat(6) { l.onMessage(it.toLong()) }
        assertEquals("the two oldest were paid to keep the books", 2, acks)
        assertEquals(4, l.outstanding)
    }

    @Test fun nothingIsSentOnceTheSessionIsClosed() {
        val l = ledger()
        l.onMessage(0)
        l.close()
        l.onOutput(1); l.onNeverOutput(); l.drain(); l.expire(5000); l.onMessage(6)
        assertEquals(0, acks)
        assertNull(l.summary(60_000))
    }

    @Test fun theSummaryReportsTheWindowAndStartsOver() {
        val l = ledger()
        assertNull("no traffic, no line", l.summary(10_000))
        l.onMessage(100); l.onMessage(110); l.onMessage(120)
        l.onNeverOutput()
        l.onOutput(150); l.onOutput(160)
        l.onWouldDrop(); l.onWouldDrop()
        assertNull("window not over", l.summary(4000))
        val line = l.summary(5100)!!
        assertEquals("flow window 5.0s outstanding-max=3 credits=3 released=2 acks output=2 never=1 valve=0 extra-out=0 would-drop=2 leak=0 unmatched=0 dup-pts=0 service-ms=0.0 age-p50=0 age-p95=0 age-max=0", line)
        assertNull("counters restarted", l.summary(10_200))
    }

    @Test fun everyMessageIsPaidExactlyOnceOnEveryPath() {
        // A random mix of everything that can happen to a message; whatever the order, at the end of
        // the session acks equal messages, and at no time do acks exceed messages.
        for (seed in 1..200) {
            acks = 0
            val random = Random(seed.toLong())
            val l = ledger(timeoutMs = 300, capacity = 64)
            var now = 0L
            var messages = 0
            // What the decoder side holds: frames fed and not yet released (the ledger does not know).
            var inCodec = 0
            repeat(400) {
                now += random.nextInt(40)
                when (random.nextInt(8)) {
                    0, 1, 2 -> { l.onMessage(now); messages++; inCodec++ } // a frame arrives and is fed
                    3 -> if (inCodec > 0) { inCodec--; l.onOutput(now) } // released
                    4 -> if (inCodec > 0) { inCodec--; l.onNeverOutput() } // dropped, config or no input buffer
                    5 -> if (random.nextInt(20) == 0) { inCodec = 0; l.drain() } // restart or surface loss
                    6 -> l.expire(now)
                    else -> if (inCodec > 0 && random.nextInt(10) == 0) inCodec-- // the codec swallowed one silently
                }
                assertTrue("seed $seed: $acks acks for $messages messages", acks <= messages)
            }
            l.drain()
            assertEquals("seed $seed", messages, acks)
        }
    }

    @Test fun aSilentlySwallowedFrameCostsOneValveAckAndNoMoreThanThat() {
        val l = ledger(timeoutMs = 1000)
        // 3 frames arrive, the codec outputs 2, and the third is swallowed with no event.
        l.onMessage(0); l.onMessage(33); l.onMessage(66)
        l.onOutput(70); l.onOutput(100)
        assertEquals(2, acks)
        l.expire(500)
        assertEquals(2, acks)
        l.expire(1066)
        assertEquals(3, acks)
    }

    /** A frame the codec swallows without an event must not leave a credit open while video flows. */
    @Test fun leaksUnderContinuousFlowAreRecoveredByIdentity() {
        val l = ledger()
        var now = 0L
        var out = 0
        for (i in 1..600) { // 10 s at 60 fps, one frame in 60 swallowed, a window of 16 in flight
            now += 16
            l.onMessage(now)
            l.onFed(i * 1000L, now)
            if (i % 60 != 0) { l.onOutput(now, i * 1000L); out++ }
            assertTrue("window must not shrink (i=$i, outstanding=${l.outstanding})", l.outstanding <= 2)
            l.expire(now)
        }
        l.drain()
        assertEquals("every message paid, none by the valve", 600, acks)
        assertEquals(0, l.outstanding)
        assertTrue(l.summary(now + 5000)!!.contains("leak=9"))
    }

    @Test fun anOutputWithoutAUsableTimeStillPaysOne() {
        val l = ledger()
        l.onMessage(0); l.onFed(500, 0)
        l.onOutput(10, -1) // time below everything registered: the codec did not carry it through
        assertEquals(1, acks)
        assertTrue(l.summary(6000)!!.contains("unmatched=1"))
    }

    @Test fun aFailedQueueCallIsNotRegistered() {
        val l = ledger()
        l.onMessage(0); l.onFed(100, 0); l.onFedFailed(100); l.onNeverOutput()
        l.onMessage(1); l.onFed(200, 1); l.onOutput(2, 200)
        assertEquals(2, acks)
        assertEquals(0, l.outstanding)
    }

    /**
     * One decoded frame per [intervalMs] that the decoder spent [serviceMs] on: the message and the
     * feed were [serviceMs] before the release, as for a decoder with that much work per frame.
     */
    private fun run(l: VideoAckLedger, steps: Int, intervalMs: Long, from: Long, firstPts: Long, serviceMs: Long = intervalMs): Long {
        var now = from
        for (i in 0 until steps) {
            now += intervalMs
            val pts = firstPts + i
            l.onMessage(now - serviceMs); l.onFed(pts, now - serviceMs); l.onOutput(now, pts)
        }
        return now
    }

    @Test fun theSummaryCarriesTheRealCreditAgeAndTheServiceTime() {
        val l = ledger()
        run(l, 60, 50, 0, 1)
        assertEquals("every frame is paid as it comes out, nothing is held", 60, acks)
        val line = l.summary(10_000)!!
        assertTrue("the real age of the paid credit is logged: $line", "age-p50=50 age-p95=50 age-max=50" in line)
        assertTrue("the decoder's time per frame is logged: $line", "service-ms=50.0" in line)
    }

    @Test fun aSlowPhoneAndAWifiStallDoNotLookLikeASlowDecoder() {
        val l = ledger()
        var now = run(l, 100, 33, 0, 1, serviceMs = 5) // 30 fps phone, decoder takes 5 ms
        now = run(l, 1, 400, now, 1000, serviceMs = 5) // one 400 ms hiccup on the link
        run(l, 30, 33, now, 2000, serviceMs = 5)
        assertEquals(131, acks)
        assertTrue("service-ms=5.0" in l.summary(10_000)!!)
    }

    @Test fun aRepeatedPresentationTimeOwesNothingTwice() {
        val l = ledger()
        l.onMessage(0); l.onMessage(1); l.onFed(10, 1)
        l.onOutput(5, 10)
        l.onOutput(6, 10) // the same time again
        l.onOutput(7, 5)  // an earlier one
        assertEquals(1, acks)
        assertTrue("dup-pts=2" in l.summary(6000)!!)
    }
}
