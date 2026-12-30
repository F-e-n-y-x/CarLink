package com.carlink.core.connection

import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FytPhoneLinkCutTest {
    private val iphone = SessionRequest(Engine.CARPLAY, Transport.WIRELESS, "AA:BB", "iPhone")
    private fun carPlay(phase: SessionState.Phase, transport: Transport = Transport.WIRELESS) =
        SessionState.Active(iphone.copy(transport = transport), null, 1, phase)
    private val connected = carPlay(SessionState.Phase.Connected)
    private val starting = carPlay(SessionState.Phase.Starting)

    private val retrying = carPlay(SessionState.Phase.Retrying(1, FailureReason.BLUETOOTH))
    private val failed = SessionState.Failed(iphone, null, FailureReason.BLUETOOTH, null)

    private class Stored(override var cut: Boolean = false) : FytPhoneLinkCut.Flag

    private class Harness(stored: Boolean = false, var answer: Boolean = true) {
        val flag = Stored(stored)
        val sent = mutableListOf<Boolean>()
        val lines = mutableListOf<String>()
        var held: ((Boolean) -> Unit)? = null
        var hold = false
        /** The fake scheduler: delays asked for, and the blocks waiting. */
        val delays = mutableListOf<Long>()
        val timers = mutableListOf<() -> Unit>()
        val cut = FytPhoneLinkCut(flag, { cut, done -> sent += cut; if (hold) held = done else done(answer) }, { lines += it },
            { delay, block -> delays += delay; timers += block; { timers.remove(block) } })
        fun fireTimer() = timers.removeAt(0).invoke()
    }

    @Test fun cutsOnEachEntryIntoConnectedWiredOrWireless() {
        assertNull(FytPhoneLinkCut.decide(starting, owed = false, sentThisConnection = false, enabled = true))
        assertEquals(FytPhoneLinkCut.Command.CUT, FytPhoneLinkCut.decide(connected, false, false, true))
        assertEquals(FytPhoneLinkCut.Command.CUT,
            FytPhoneLinkCut.decide(carPlay(SessionState.Phase.Connected, Transport.USB), false, false, true))
        assertNull(FytPhoneLinkCut.decide(connected, owed = true, sentThisConnection = true, enabled = true))
    }

    @Test fun neverForAndroidAutoOrWhenTheSwitchIsOff() {
        val aa = SessionState.Active(iphone.copy(engine = Engine.ANDROID_AUTO), null, 1, SessionState.Phase.Connected)
        assertNull(FytPhoneLinkCut.decide(aa, false, false, true))
        assertNull(FytPhoneLinkCut.decide(connected, false, false, enabled = false))
        assertEquals(FytPhoneLinkCut.Command.RESTORE, FytPhoneLinkCut.decide(connected, owed = true, sentThisConnection = true, enabled = false))
    }

    @Test fun leavesTheLinkAloneWhileTheSessionReconnects() {
        assertNull(FytPhoneLinkCut.decide(starting, owed = true, sentThisConnection = false, enabled = true))
        assertNull(FytPhoneLinkCut.decide(retrying, owed = true, sentThisConnection = false, enabled = true))
    }

    @Test fun aStaleOwedRestoreFromAnEarlierProcessStillCutsTheNextSession() {
        // CarLink was killed mid-session; ACC-on relinked the phone before this process started.
        val h = Harness(stored = true)
        h.cut.onState(starting, enabled = true)
        assertTrue(h.sent.isEmpty())
        h.cut.onState(connected, enabled = true)
        assertEquals(listOf(true), h.sent)
        assertTrue(h.flag.cut)
    }

    @Test fun reconnectAfterALinkLossCutsAgain() {
        val h = Harness()
        h.cut.onState(connected, enabled = true)
        h.cut.onState(connected.copy(notice = null, connectedAt = 5L), enabled = true) // same connection: once
        h.cut.onState(retrying, enabled = true)
        h.cut.onState(connected, enabled = true)
        assertEquals(listOf(true, true), h.sent)
    }

    @Test fun restoresOnEveryEndOfTheSession() {
        val ends = listOf(
            SessionState.Idle,
            failed,
            SessionState.Blocked(iphone, listOf(Problem.CAR_HOTSPOT_OFF)),
            SessionState.Active(iphone.copy(engine = Engine.ANDROID_AUTO), null, 1, SessionState.Phase.Starting),
        )
        ends.forEach { end ->
            val h = Harness()
            h.cut.onState(connected, enabled = true)
            h.cut.onState(end, enabled = true)
            assertEquals("after $end", listOf(true, false), h.sent)
            assertFalse(h.flag.cut)
        }
    }

    @Test fun turningTheSwitchOffAndOnAgainRestoresThenCutsAgain() {
        val h = Harness()
        h.cut.onState(connected, enabled = true)
        h.cut.onState(connected, enabled = false)
        h.cut.onState(connected, enabled = true)
        assertEquals(listOf(true, false, true), h.sent)
    }

    @Test fun anOwedRestoreFromAKilledProcessIsSentAtStart() {
        val h = Harness(stored = true)
        h.cut.onState(SessionState.Idle, enabled = true)
        assertEquals(listOf(false), h.sent)
        assertFalse(h.flag.cut)
        assertTrue(h.lines.single().contains("restored"))
    }

    @Test fun nothingIsSentAtStartWithoutAnOwedRestore() {
        val h = Harness()
        h.cut.onState(SessionState.Idle, enabled = true)
        assertTrue(h.sent.isEmpty())
        assertTrue(h.timers.isEmpty())
    }

    @Test fun theRestoreIsOwedBeforeTheStereoAnswers() {
        val h = Harness().apply { hold = true }
        h.cut.onState(connected, enabled = true)
        assertTrue(h.flag.cut) // a kill now still owes a restore
        h.cut.onState(SessionState.Idle, enabled = true) // waits for the answer
        assertEquals(listOf(true), h.sent)
        h.hold = false
        h.held!!(true)
        assertEquals(listOf(true, false), h.sent)
        assertFalse(h.flag.cut)
    }

    @Test fun aFailedCutOwesNothingNew() {
        val h = Harness(answer = false)
        h.cut.onState(connected, enabled = true)
        assertFalse(h.flag.cut)
        assertTrue(h.lines.single().endsWith("cut: failed"))
        h.cut.onState(SessionState.Idle, enabled = true)
        assertEquals(listOf(true), h.sent)
    }

    @Test fun aFailedRestoreIsRetriedOnABackoffWithoutANewState() {
        val h = Harness(stored = true, answer = false)
        h.cut.onState(SessionState.Idle, enabled = true)
        assertEquals(listOf(10_000L), h.delays)
        h.fireTimer()
        h.fireTimer()
        h.fireTimer()
        assertEquals(listOf(10_000L, 30_000L, 60_000L, 60_000L), h.delays)
        assertEquals(listOf(false, false, false, false), h.sent)
        h.answer = true
        h.fireTimer()
        assertFalse(h.flag.cut)
        assertTrue(h.timers.isEmpty())
        assertTrue(h.lines.last().contains("restored"))
    }

    @Test fun accOnRetriesAnOwedRestoreAtOnce() {
        val h = Harness(stored = true, answer = false)
        h.cut.onState(SessionState.Idle, enabled = true)
        h.answer = true
        h.cut.retryNow()
        assertEquals(listOf(false, false), h.sent)
        assertFalse(h.flag.cut)
        assertTrue(h.timers.isEmpty())
        h.cut.retryNow() // nothing owed: nothing sent
        assertEquals(2, h.sent.size)
    }

    @Test fun aConnectThatArrivesWhileARestoreFailsIsCutAtOnce() {
        val h = Harness(stored = true, answer = false)
        h.cut.onState(SessionState.Idle, enabled = true) // restore fails, retry on a timer
        h.hold = true
        h.cut.retryNow() // ACC on: the restore goes out again and waits for the stereo
        h.cut.onState(connected, enabled = true) // CarPlay connects meanwhile
        h.hold = false
        h.held!!.invoke(false) // the restore fails
        assertEquals(listOf(false, false, true), h.sent)
        assertTrue(h.timers.isEmpty())
    }

    @Test fun aNewSessionStopsTheRetries() {
        val h = Harness(stored = true, answer = false)
        h.cut.onState(SessionState.Idle, enabled = true)
        h.answer = true
        h.cut.onState(connected, enabled = true)
        assertTrue(h.timers.isEmpty())
        assertEquals(listOf(false, true), h.sent)
    }

    /** #126's log, 2026-12-29 20:01:18: cut ok, state 0 after 3 s, 2 again after 2 s, then the call on the stereo's phone. */
    @Test fun aLinkThatComesBackDuringCarPlayIsCutAgain() {
        val h = Harness()
        h.cut.onPhoneState(2)
        h.cut.onState(connected, enabled = true)
        h.cut.onPhoneState(2) // still the link just cut
        assertTrue(h.timers.isEmpty())
        h.cut.onPhoneState(0)
        h.cut.onPhoneState(2)
        assertEquals(listOf(1_000L), h.delays)
        h.fireTimer()
        assertEquals(listOf(true, true), h.sent)
        h.cut.onPhoneState(0) // stays down
        assertTrue(h.timers.isEmpty())
        h.cut.onState(SessionState.Idle, enabled = true)
        assertEquals(listOf(true, true, false), h.sent)
        assertFalse(h.flag.cut)
    }

    @Test fun aLinkThatKeepsComingBackIsLeftAloneAfterThreeMoreCuts() {
        val h = Harness()
        h.cut.onState(connected, enabled = true)
        repeat(3) { h.cut.onPhoneState(0); h.cut.onPhoneState(2); h.fireTimer() }
        repeat(2) { h.cut.onPhoneState(0); h.cut.onPhoneState(2) }
        assertEquals(listOf(1_000L, 5_000L, 15_000L), h.delays)
        assertEquals(List(4) { true }, h.sent)
        assertEquals(1, h.lines.count { "leaving it" in it })
        // A new connection starts over.
        h.cut.onState(retrying, enabled = true)
        h.cut.onState(connected, enabled = true)
        h.cut.onPhoneState(0); h.cut.onPhoneState(2)
        assertEquals(1, h.timers.size)
    }

    @Test fun aFailedFurtherCutIsTriedAgainAndThenGivenUp() {
        val h = Harness()
        h.cut.onState(connected, enabled = true)
        h.cut.onPhoneState(0)
        h.answer = false
        h.cut.onPhoneState(2) // the link stays up from here: no new state arrives
        repeat(3) { h.fireTimer() }
        assertEquals(listOf(1_000L, 5_000L, 15_000L), h.delays)
        assertEquals(List(4) { true }, h.sent)
        assertTrue(h.timers.isEmpty())
        assertEquals(1, h.lines.count { "leaving it" in it })
        assertTrue("the first cut is still owed back", h.flag.cut)
    }

    @Test fun aCallOnTheStereosPhoneIsNeverCut() {
        val h = Harness()
        h.cut.onState(connected, enabled = true)
        h.cut.onPhoneState(0)
        h.cut.onPhoneState(2)
        h.cut.onPhoneState(3) // dialling before the cut went out
        assertTrue(h.timers.isEmpty())
        h.cut.onPhoneState(5)
        assertEquals(listOf(true), h.sent)
        h.cut.onPhoneState(2) // the call ended
        h.fireTimer()
        assertEquals(listOf(true, true), h.sent)
    }

    @Test fun noFurtherCutOnceCarPlayEndedOrTheSwitchIsOff() {
        for ((state, enabled) in listOf(SessionState.Idle to true, retrying to true, connected to false)) {
            val h = Harness()
            h.cut.onState(connected, enabled = true)
            h.cut.onPhoneState(0)
            h.cut.onPhoneState(2)
            h.cut.onState(state, enabled)
            assertTrue(h.timers.isEmpty())
            h.cut.onPhoneState(0)
            h.cut.onPhoneState(2)
            assertTrue(h.timers.isEmpty())
            assertEquals(1, h.sent.count { it })
        }
    }

    @Test fun nonFytUnitsGetNoLinkCut() {
        assertNull(FytHeadUnit.phoneLinkCutIf(fyt = false, mainServer = true, flag = Stored(true), send = { _, _ -> error("sent") }))
        assertNull(FytHeadUnit.phoneLinkCutIf(fyt = true, mainServer = false, flag = Stored(true), send = { _, _ -> error("sent") }))
    }

    @Test fun stereoBluetoothUpdatesAreLoggedOnChangeAndCapped() {
        val lines = mutableListOf<String>()
        val log = BtUpdateLog { lines += it }
        log.update(BtUpdateLog.PHONE_STATE, intArrayOf(1))
        log.update(BtUpdateLog.PHONE_STATE, intArrayOf(1))
        log.update(7, intArrayOf(3)) // not watched
        assertEquals(listOf("FYT: stereo Bluetooth phone state (2/9) = [1]"), lines)
        repeat(50) { log.update(BtUpdateLog.PLAY_STATE, intArrayOf(it % 2)) }
        assertEquals(1 + BtUpdateLog.MAX_LINES, lines.size)
        assertTrue(lines.last().endsWith("further changes not logged"))
        log.reset()
        log.update(BtUpdateLog.PLAY_STATE, intArrayOf(0))
        assertEquals(2 + BtUpdateLog.MAX_LINES, lines.size)
    }
}
