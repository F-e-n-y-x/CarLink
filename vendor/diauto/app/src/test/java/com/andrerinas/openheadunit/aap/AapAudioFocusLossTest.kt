package com.andrerinas.openheadunit.aap

import android.app.Application
import android.content.Context
import android.media.AudioManager
import com.andrerinas.openheadunit.aap.protocol.proto.Control
import com.andrerinas.openheadunit.decoder.AudioDecoder
import com.andrerinas.openheadunit.utils.Settings
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowAudioManager
import org.robolectric.shadows.ShadowSystemClock

/** CarLink: open-headunit #1488, that [AapAudio] itself reports the loss, with the listener Android really holds. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class AapAudioFocusLossTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val settings = Settings(context)
    private val gain = Control.AudioFocusRequestNotification.AudioFocusRequestType.GAIN_VALUE
    private var lost = 0
    private val heard = mutableListOf<Int>()

    private fun audio() = AapAudio(AudioDecoder(), audioManager, settings, context) { lost++ }

    private fun AapAudio.phoneAsksForFocus() =
        requestFocusChange(AudioManager.STREAM_MUSIC, gain, AudioManager.OnAudioFocusChangeListener { heard += it })

    /** What Android calls when another app takes the focus. */
    private fun held(): AudioManager.OnAudioFocusChangeListener {
        val request = shadowOf(audioManager).lastAudioFocusRequest
        assertNotNull(request)
        return request.listener
    }

    /** The phone asks, and another app takes the focus for good [afterMs] later. */
    private fun AapAudio.askThenLose(afterMs: Long) {
        phoneAsksForFocus()
        ShadowSystemClock.advanceBy(Duration.ofMillis(afterMs))
        held().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
    }

    @Test fun theRadioTakingTheSoundIsReportedOnceAndAgainAfterTheNextRequest() {
        settings.staticAudioFocus = false
        val audio = audio()
        audio.askThenLose(60_000)
        held().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(1, lost)
        assertEquals("the phone's own listener still hears it", 2, heard.size)
        repeat(3) { audio.askThenLose(60_000) }
        assertEquals(4, lost)
    }

    @Test fun anAppThatTakesTheSoundBackAtOnceEachTimeStopsPausingThePhone() {
        settings.staticAudioFocus = false
        val audio = audio()
        repeat(4) { audio.askThenLose(100) }
        assertEquals("told once, then left alone", 1, lost)
        assertFalse("and focus is not asked for again", audio.shouldHonourProtocolFocusRequest(isRelease = false))
        audio.askThenLose(60_000)
        assertEquals(1, lost)

        audio.releaseAllFocus()
        audio.askThenLose(60_000)
        assertEquals("a new session starts afresh", 2, lost)
    }

    @Test fun aLossLongAfterTheRequestStartsTheCountAgain() {
        settings.staticAudioFocus = false
        val audio = audio()
        audio.askThenLose(100)
        audio.askThenLose(60_000)
        audio.askThenLose(100)
        assertEquals(3, lost)
    }

    @Test fun aLateLossOfAnOlderRequestDoesNotTouchTheNewerOne() {
        settings.staticAudioFocus = false
        val audio = audio()
        audio.phoneAsksForFocus()
        val old = held()
        audio.phoneAsksForFocus()
        old.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(0, lost)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
        held().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(1, lost)
    }

    @Test fun aRefusedRequestKeepsTheOneWeHold() =
        refusedDuringACall({ it.audioFocusRequest }) { shadowOf(audioManager).lastAbandonedAudioFocusRequest }

    @Test @Config(sdk = [25]) fun aRefusedRequestKeepsTheOneWeHoldBeforeAndroid8() =
        refusedDuringACall({ it.listener }) { shadowOf(audioManager).lastAbandonedAudioFocusListener }

    /** Android refuses focus during a call; what we held stays ours, watched, and is given back later. */
    private fun refusedDuringACall(asked: (ShadowAudioManager.AudioFocusRequest) -> Any?, givenBack: () -> Any?) {
        settings.staticAudioFocus = false
        val audio = audio()
        audio.phoneAsksForFocus()
        val kept = held()
        val keptRequest = asked(shadowOf(audioManager).lastAudioFocusRequest)
        assertNotNull(keptRequest)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))

        shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_FAILED, audio.phoneAsksForFocus())
        assertNotSame(kept, held())
        assertNull("the old one is not given back", givenBack())
        kept.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals("and its loss still counts", 1, lost)

        shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        audio.phoneAsksForFocus()
        assertSame("a granted one replaces it", keptRequest, givenBack())
    }

    @Test fun aPassingLossIsNotReported() {
        settings.staticAudioFocus = false
        audio().phoneAsksForFocus()
        held().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(0, lost)
    }

    @Test fun permanentFocusModeReportsNothing() {
        settings.staticAudioFocus = true
        audio().phoneAsksForFocus()
        held().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(0, lost)
    }

    @Test fun nothingIsReportedAfterTheSessionGaveItsFocusBack() {
        settings.staticAudioFocus = false
        val audio = audio()
        audio.phoneAsksForFocus()
        val listener = held()
        audio.releaseAllFocus()
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(0, lost)
    }
}
