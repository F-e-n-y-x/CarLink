package com.andrerinas.openheadunit.aap

import android.media.AudioManager.AUDIOFOCUS_GAIN
import android.media.AudioManager.AUDIOFOCUS_LOSS
import android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
import android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
import org.junit.Assert.assertEquals
import org.junit.Test

class FocusLossWatchTest {
    private var now = 0L
    private var told = 0
    private val losses = mutableListOf<Long>()
    private val heard = mutableListOf<Int>()
    private val watch = FocusLossWatch({ now }, { losses += it; true }) { told++ }
    private fun grab() = watch.Grab { heard += it }

    @Test fun `the radio taking the sound for good is reported once for both requests`() {
        val phoneAsked = grab().also { watch.take(it, permanent = true) }
        val playback = grab().also { watch.take(it, permanent = false) }
        now = 700
        phoneAsked.onAudioFocusChange(AUDIOFOCUS_LOSS)
        playback.onAudioFocusChange(AUDIOFOCUS_LOSS)
        assertEquals(1, told)
        assertEquals(listOf(700L), losses)
        assertEquals(2, heard.size)
    }

    @Test fun `a passing loss is not reported, and a real one after it is`() {
        val playback = grab().also { watch.take(it, permanent = false) }
        listOf(AUDIOFOCUS_LOSS_TRANSIENT, AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, AUDIOFOCUS_GAIN).forEach(playback::onAudioFocusChange)
        assertEquals(0, told)
        playback.onAudioFocusChange(AUDIOFOCUS_LOSS)
        assertEquals(1, told)
    }

    @Test fun `our own permanent request evicting our other one is not a loss`() {
        val playback = grab().also { watch.take(it, permanent = false) }
        val phoneAsked = grab().also { watch.take(it, permanent = true) }
        playback.onAudioFocusChange(AUDIOFOCUS_LOSS)
        assertEquals(0, told)
        phoneAsked.onAudioFocusChange(AUDIOFOCUS_LOSS)
        assertEquals(1, told)
    }

    @Test fun `a late loss of an old request does not touch the newer one`() {
        val old = grab().also { watch.take(it, permanent = false) }
        val new = grab().also { watch.take(it, permanent = false, replaced = old) }
        old.onAudioFocusChange(AUDIOFOCUS_LOSS)
        assertEquals(0, told)
        new.onAudioFocusChange(AUDIOFOCUS_LOSS)
        assertEquals(1, told)
    }

    @Test fun `a loss is no loss while a newer request of ours holds the sound`() {
        val playback = grab().also { watch.take(it, permanent = false) }
        val phoneAsked = grab().also { watch.take(it, permanent = false) }
        playback.onAudioFocusChange(AUDIOFOCUS_LOSS)
        assertEquals(0, told)
        phoneAsked.onAudioFocusChange(AUDIOFOCUS_LOSS)
        assertEquals(1, told)
    }

    @Test fun `a request refused, given back or from an ended session is ignored`() {
        val refused = grab().also { watch.take(it, permanent = false) }
        watch.drop(refused)
        refused.onAudioFocusChange(AUDIOFOCUS_LOSS)
        val ended = grab().also { watch.take(it, permanent = false) }
        watch.close()
        ended.onAudioFocusChange(AUDIOFOCUS_LOSS)
        assertEquals(0, told)
    }
}
