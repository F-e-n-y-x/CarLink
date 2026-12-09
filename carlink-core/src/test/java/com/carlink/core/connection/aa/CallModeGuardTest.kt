package com.carlink.core.connection.aa

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import com.andrerinas.openheadunit.aap.protocol.Channel
import com.andrerinas.openheadunit.utils.Settings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [28], application = android.app.Application::class)
class CallModeGuardTest {
    private val call = "BluetoothHeadsetClientCall{mDevice: 1464044510, mId: 1, mUUID: 5e0cf322, mState: TERMINATED, " +
        "mNumber: 5550100, mMultiParty: false, mOutgoing: true, mInBandRing: false}"
    private val app = RuntimeEnvironment.getApplication()
    private val am = app.getSystemService(AudioManager::class.java)

    @After fun stopGuard() { CallModeGuard.sessionStopped() }

    @Test fun anAndroidAutoReconnectInsideOneSessionKeepsTheEndedCall() {
        // A short wireless drop: the stuck call mode is still there, so the guard must still act on it.
        afterACall(AudioManager.MODE_IN_CALL)
        CallModeGuard.stop()
        CallModeGuard.start(app)
        assertTrue(CallModeGuard.callEnded)
        // CarLink's own stop ends the session: the next one starts without the last call.
        CallModeGuard.sessionStopped()
        CallModeGuard.start(app)
        assertFalse(CallModeGuard.callEnded)
    }

    /**
     * A call starts and is answered while Android Auto reconnects (no transport): the receiver still hears it, so
     * the next prompt leaves the live call's IN_CALL alone instead of putting RINGTONE over it.
     */
    @Test fun aCallStartedWhileAndroidAutoReconnectsIsNeverTakenOver() {
        afterACall(AudioManager.MODE_IN_CALL)
        CallModeGuard.stop()
        app.sendBroadcast(android.content.Intent("android.bluetooth.headsetclient.profile.action.AG_CALL_CHANGED")
            .putExtra("android.bluetooth.headsetclient.extra.CALL", "{mId: 2, mState: ACTIVE}"))
        app.sendBroadcast(android.content.Intent("android.bluetooth.headsetclient.profile.action.AUDIO_STATE_CHANGED")
            .putExtra("android.bluetooth.profile.extra.STATE", 2))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        CallModeGuard.start(app)
        assertNull(prompt())
        assertEquals("the live call's mode is left alone", AudioManager.MODE_IN_CALL, am.mode)
    }

    /** CarLink's stop forgets the calls at once, so a start right after it begins clean. */
    @Test fun carLinksStopForgetsTheCallsAtOnce() {
        afterACall(AudioManager.MODE_IN_CALL)
        CallModeGuard.sessionStopped()
        assertFalse(CallModeGuard.callEnded)
        assertEquals(0L, CallModeGuard.audioClosedAt)
        CallModeGuard.start(app)
        assertNull(prompt())
        assertEquals("no ended call in this session", AudioManager.MODE_IN_CALL, am.mode)
    }

    /** A session runs, a call ended and its audio closed 5 s ago, and the mode is now [mode]. */
    private fun afterACall(mode: Int, separateStreams: Boolean = true) {
        app.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("separate-audio-streams", separateStreams).putBoolean("car-volume-groups", false).commit()
        CallModeGuard.start(app)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        CallModeGuard.callEnded = true
        CallModeGuard.audioClosedAt = SystemClock.elapsedRealtime() - 5_000
        am.mode = mode
    }

    private fun prompt(channel: Int = Channel.ID_AU1) = CallModeGuard.trackStream(channel, AudioManager.STREAM_VOICE_CALL)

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
        CallModeGuard.start(app)
        am.mode = AudioManager.MODE_IN_CALL
        assertTrue(CallModeGuard.takeOver(am, "test"))
        assertEquals(AudioManager.MODE_RINGTONE, am.mode)
        assertTrue("already held: nothing to do", CallModeGuard.takeOver(am, "test"))
        CallModeGuard.release(am, "a call is starting")
        assertEquals("the request is withdrawn", AudioManager.MODE_NORMAL, am.mode)
        CallModeGuard.release(am, "again") // not held: leaves the mode alone
        am.mode = AudioManager.MODE_IN_CALL
        CallModeGuard.release(am, "again")
        assertEquals(AudioManager.MODE_IN_CALL, am.mode)
    }

    @Test fun noTakeOverOutsideASession() {
        am.mode = AudioManager.MODE_IN_CALL
        assertFalse(CallModeGuard.takeOver(am, "test"))
        assertEquals(AudioManager.MODE_IN_CALL, am.mode)
    }

    /** The control for the cases below: a stuck IN_CALL at a prompt is set back to NORMAL (Robolectric lets it). */
    @Test fun aStuckCallModeIsSetBackAtAPrompt() {
        afterACall(AudioManager.MODE_IN_CALL)
        assertNull(prompt())
        assertEquals(AudioManager.MODE_NORMAL, am.mode)
    }

    @Test fun onlyDirectionsOnTheCallStreamInASessionAreTouched() {
        afterACall(AudioManager.MODE_IN_CALL)
        assertNull("the other speech channel", prompt(Channel.ID_AU2))
        assertNull("not on the call stream", CallModeGuard.trackStream(Channel.ID_AU1, AudioManager.STREAM_MUSIC))
        assertEquals(AudioManager.MODE_IN_CALL, am.mode)
        CallModeGuard.stop()
        assertNull("no session", prompt())
        assertEquals(AudioManager.MODE_IN_CALL, am.mode)
    }

    /** Car volume groups or one stream: DiAuto's AU1 routing is its own, the mode is left alone. */
    @Test fun nothingWithoutSeparateAudioStreams() {
        afterACall(AudioManager.MODE_IN_CALL, separateStreams = false)
        assertNull(prompt())
        assertEquals(AudioManager.MODE_IN_CALL, am.mode)
    }

    /** VoIP apps and DiAuto's own Bluetooth-headset microphone use IN_COMMUNICATION: never touched. */
    @Test fun inCommunicationIsNeverTouched() {
        afterACall(AudioManager.MODE_IN_COMMUNICATION)
        assertNull(prompt())
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, am.mode)
    }

    /** Once NORMAL is seen, the ended call no longer counts: a later IN_CALL is not taken for a stuck one. */
    @Test fun theEndedCallClearsOnceTheModeIsNormal() {
        afterACall(AudioManager.MODE_NORMAL)
        assertNull(prompt())
        assertFalse(CallModeGuard.callEnded)
        assertEquals(0L, CallModeGuard.audioClosedAt)
        am.mode = AudioManager.MODE_IN_CALL
        assertNull(prompt())
        assertEquals(AudioManager.MODE_IN_CALL, am.mode)
    }

    @Test fun modesAreNamedInTheLog() {
        assertEquals("NORMAL", CallModeGuard.modeName(AudioManager.MODE_NORMAL))
        assertEquals("IN_CALL", CallModeGuard.modeName(AudioManager.MODE_IN_CALL))
        assertEquals("MODE_7", CallModeGuard.modeName(7))
    }
}
