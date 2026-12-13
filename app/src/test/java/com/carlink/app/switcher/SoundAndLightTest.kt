package com.carlink.app.switcher

import org.junit.Assert.assertEquals
import org.junit.Test

class SoundAndLightTest {
    @Test
    fun percentCoversTheRange() {
        assertEquals(0, SoundAndLight.percent(0, 0, 15))
        assertEquals(100, SoundAndLight.percent(15, 0, 15))
        assertEquals(53, SoundAndLight.percent(8, 0, 15))
        // A stream whose minimum is not 0 (Android 9+ reports it), and values outside the range.
        assertEquals(0, SoundAndLight.percent(1, 1, 7))
        assertEquals(100, SoundAndLight.percent(9, 1, 7))
        assertEquals(0, SoundAndLight.percent(-3, 0, 255))
        // A stereo that reports no range.
        assertEquals(0, SoundAndLight.percent(5, 4, 4))
    }

    @Test
    fun indexRoundTripsThroughPercent() {
        assertEquals(0, SoundAndLight.index(0, 0, 15))
        assertEquals(15, SoundAndLight.index(100, 0, 15))
        assertEquals(8, SoundAndLight.index(53, 0, 15))
        assertEquals(1, SoundAndLight.index(-20, 1, 7))
        assertEquals(7, SoundAndLight.index(140, 1, 7))
        for (i in 0..15) assertEquals(i, SoundAndLight.index(SoundAndLight.percent(i, 0, 15), 0, 15))
    }

    @Test
    fun brightnessStaysReadable() {
        assertEquals(255, SoundAndLight.brightnessValue(100, 255))
        assertEquals(128, SoundAndLight.brightnessValue(50, 255))
        // Never darker than about 4 %: the dimmer, not brightness, takes the screen further down.
        assertEquals(10, SoundAndLight.brightnessValue(0, 255))
        assertEquals(10, SoundAndLight.brightnessValue(2, 255))
    }
}
