package com.carlink.core.connection

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneMusicTest {
    private var now = 100_000L
    private val phone = PhoneMusic { now }

    @Test fun musicTheDriverStartsWhileCarLinkWaitsCounts() {
        phone.onWaiting()
        now += 60_000
        assertTrue(phone.onPlaying(true))
        assertTrue(phone.driverStarted)
        assertFalse("the same state again is no start", phone.onPlaying(true))
        phone.onPlaying(false)
        assertFalse("paused again: the car keeps the sound", phone.driverStarted)
    }

    @Test fun aPhoneThatPlaysByItselfAsItConnectsDoesNot() {
        phone.onWaiting()
        now += PhoneMusic.OWN_START_MS - 1
        assertFalse(phone.onPlaying(true))
        now += 60_000
        assertFalse(phone.driverStarted)
        // The driver pauses and plays: theirs.
        phone.onPlaying(false)
        now += 3_000
        assertTrue(phone.onPlaying(true))
    }

    @Test fun musicThatAlreadyPlayedAndItsNextSongDoNot() {
        phone.onPlaying(true)
        phone.onWaiting()
        now += 60_000
        assertFalse(phone.onPlaying(true))
        phone.onPlaying(false)
        now += PhoneMusic.BREAK_MS - 1
        assertFalse(phone.onPlaying(true))
        assertFalse(phone.driverStarted)
    }

    @Test fun withoutWaitingNothingCounts() {
        assertFalse(phone.onPlaying(true))
        phone.onPlaying(false)
        phone.onWaiting()
        phone.onWaitOver()
        now += 60_000
        assertFalse(phone.onPlaying(true))
    }
}
