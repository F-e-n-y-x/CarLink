package com.andrerinas.openheadunit.aap

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Test

class FocusLossWatchTest {
    private var lost = 0
    private val heard = mutableListOf<Int>()
    private val watch = FocusLossWatch { lost++ }
    private val phoneAsked = watch.Listener { heard += it }
    private val playback = watch.Listener { heard += it }

    @Test fun `the radio taking the sound for good is reported once for both listeners`() {
        phoneAsked.arm(permanent = true)
        playback.arm(permanent = false)
        phoneAsked.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        playback.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(1, lost)
        assertEquals(2, heard.size)
    }

    @Test fun `a passing loss is not reported, and a real one after it is`() {
        playback.arm(permanent = false)
        playback.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        playback.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        playback.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(0, lost)
        playback.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(1, lost)
    }

    @Test fun `our own permanent request evicting our listener is not a loss`() {
        playback.arm(permanent = false)
        phoneAsked.arm(permanent = true)
        playback.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(0, lost)
        phoneAsked.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(1, lost)
    }

    @Test fun `focus taken again after a loss is watched again`() {
        repeat(2) {
            playback.arm(permanent = false)
            playback.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        }
        assertEquals(2, lost)
    }

    @Test fun `a callback after the session, or before any request, is ignored`() {
        phoneAsked.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        playback.arm(permanent = false)
        watch.close()
        playback.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(0, lost)
    }
}
