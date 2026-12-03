package com.carlink.core.connection.aa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [28], application = android.app.Application::class)
class CallModeGuardTest {
    private val call = "BluetoothHeadsetClientCall{mDevice: 1464044510, mId: 1, mUUID: 5e0cf322, mState: TERMINATED, " +
        "mNumber: 5550100, mMultiParty: false, mOutgoing: true, mInBandRing: false}"

    @Test fun readsTheHiddenCallClassesText() {
        assertEquals("1" to "TERMINATED", CallModeGuard.parseCall(call))
        assertEquals("2" to "ACTIVE", CallModeGuard.parseCall("{mId: 2, mState: ACTIVE}"))
        assertNull(CallModeGuard.parseCall("something else"))
    }

    /** Only after a call was seen to end, with none live and its audio closed for two seconds. */
    @Test fun stuckOnlyAfterACallEndedAndItsAudioClosed() {
        assertTrue(CallModeGuard.stuckAfterCall(callEnded = true, liveCall = false, audioClosedAt = 1_000, now = 3_000))
        assertFalse("too soon", CallModeGuard.stuckAfterCall(true, false, 1_000, 2_500))
        assertFalse("a call is live", CallModeGuard.stuckAfterCall(true, true, 1_000, 9_000))
        assertFalse("no call seen to end", CallModeGuard.stuckAfterCall(false, false, 1_000, 9_000))
        assertFalse("audio still open", CallModeGuard.stuckAfterCall(true, false, 0, 9_000))
    }

    /** NORMAL did not take: CarLink's own RINGTONE request goes over the stuck mode, and comes off again for a call. */
    @Test fun theModeIsTakenOverAndGivenBack() {
        val am = org.robolectric.RuntimeEnvironment.getApplication().getSystemService(android.media.AudioManager::class.java)
        am.mode = android.media.AudioManager.MODE_IN_CALL
        assertTrue(CallModeGuard.takeOver(am, "test"))
        assertEquals(android.media.AudioManager.MODE_RINGTONE, am.mode)
        assertTrue("already held: nothing to do", CallModeGuard.takeOver(am, "test"))
        CallModeGuard.release(am, "a call is starting")
        assertEquals("the request is withdrawn", android.media.AudioManager.MODE_NORMAL, am.mode)
        CallModeGuard.release(am, "again") // not held: leaves the mode alone
        am.mode = android.media.AudioManager.MODE_IN_CALL
        CallModeGuard.release(am, "again")
        assertEquals(android.media.AudioManager.MODE_IN_CALL, am.mode)
    }

    /** A take-over ends with its session or process while the stereo stays stuck: the next session takes over again. */
    @Test fun aStuckModeFromBeforeTheSessionIsTakenOverAgain() {
        val inCall = android.media.AudioManager.MODE_IN_CALL
        assertTrue(CallModeGuard.resumes(stuckAt = 50_000, now = 90_000, mode = inCall))
        assertFalse("the stereo recovered", CallModeGuard.resumes(50_000, 90_000, android.media.AudioManager.MODE_NORMAL))
        assertFalse("another boot", CallModeGuard.resumes(50_000, 20_000, inCall))
        assertFalse("never taken over", CallModeGuard.resumes(-1, 90_000, inCall))
    }

    @Test fun modesAreNamedInTheLog() {
        assertEquals("NORMAL", CallModeGuard.modeName(android.media.AudioManager.MODE_NORMAL))
        assertEquals("IN_CALL", CallModeGuard.modeName(android.media.AudioManager.MODE_IN_CALL))
        assertEquals("MODE_7", CallModeGuard.modeName(7))
    }
}
