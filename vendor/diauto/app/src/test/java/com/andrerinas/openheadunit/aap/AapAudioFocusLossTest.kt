package com.andrerinas.openheadunit.aap

import android.app.Application
import android.content.Context
import android.media.AudioManager
import com.andrerinas.openheadunit.aap.protocol.proto.Control
import com.andrerinas.openheadunit.decoder.AudioDecoder
import com.andrerinas.openheadunit.utils.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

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

    @Test fun theRadioTakingTheSoundIsReportedOnceAndAgainAfterTheNextRequest() {
        settings.staticAudioFocus = false
        val audio = audio()
        audio.phoneAsksForFocus()
        val first = held()
        first.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        first.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(1, lost)
        assertEquals("the phone's own listener still hears it", 2, heard.size)

        audio.phoneAsksForFocus()
        assertSame("one listener for the whole session", first, held())
        held().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(2, lost)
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
