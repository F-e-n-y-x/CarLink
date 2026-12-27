package com.carlink.core.connection

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallResumeTest {
    private var now = 100_000L
    private val calls = CallResume { now }

    // A CS75 Plus log: app -> btphone (music still playing) -> null -> app, the music stays stopped.
    @Test fun musicStoppedForACallIsPlayedAgain() {
        calls.onMusic(true)
        assertNull(calls.onSource("btphone"))
        calls.onMusic(false)
        val token = calls.onSource("null")!!
        assertNull(calls.onSource("app"))
        assertTrue(calls.check(token, musicActive = false))
        assertFalse(calls.check(token, musicActive = false)) // once
    }

    @Test fun theCarSwitchingJustAfterTheMusicStoppedStillCounts() {
        calls.onMusic(true)
        now += 1_500
        calls.onSource("btphone")
        assertTrue(calls.check(calls.onSource("app")!!, musicActive = false))
    }

    @Test fun musicThatComesBackByItselfIsLeftAlone() {
        calls.onMusic(true)
        calls.onSource("btphone")
        assertFalse(calls.check(calls.onSource("app")!!, musicActive = true))
    }

    @Test fun musicStoppedBeforeTheCallStaysStopped() {
        calls.onMusic(true)
        now += CallResume.RECENT_MS + 1
        calls.onSource("btphone")
        assertNull(calls.onSource("app"))
    }

    @Test fun aSecondCallBeforeTheCheckMovesItToTheSecondCallsEnd() {
        calls.onMusic(true)
        calls.onSource("btphone")
        val first = calls.onSource("app")!!
        now += 10_000
        calls.onSource("btphone") // the music has not come back between the two calls
        assertFalse(calls.check(first, musicActive = false))
        val second = calls.onSource("app")!!
        assertTrue(calls.check(second, musicActive = false))
    }

    @Test fun aCallThatEndsOnTheRadioLeavesNothingToPlay() {
        calls.onMusic(true)
        calls.onSource("btphone")
        val token = calls.onSource("tuner")!!
        calls.cancel()
        assertFalse(calls.check(token, musicActive = false))
        assertFalse(calls.looksAgain(token))
        // Nor after a later call, long after the music.
        now += 60_000
        calls.onSource("btphone")
        assertNull(calls.onSource("tuner"))
    }

    @Test fun otherSourceChangesAreNotCalls() {
        calls.onMusic(true)
        assertNull(calls.onSource("btaudio"))
        assertNull(calls.onSource("app"))
    }

    @Test fun aFailedReadDuringTheCallIsNotItsEnd() {
        calls.onMusic(true)
        calls.onSource("btphone")
        assertNull(calls.onSource(null))
        assertNull(calls.onSource("btphone"))
        val token = calls.onSource("app")!!
        assertTrue(calls.check(token, musicActive = false))
    }

    // A CS75 Plus log: the phone played the music again by itself, then stopped it just before the check.
    @Test fun musicThatStopsAgainJustAfterTheCheckIsPlayedOnTheSecondLook() {
        calls.onMusic(true)
        calls.onSource("btphone")
        val token = calls.onSource("app")!!
        assertFalse(calls.check(token, musicActive = true))
        assertTrue(calls.looksAgain(token))
        assertTrue(calls.recheck(token, musicActive = false))
        assertFalse(calls.recheck(token, musicActive = false)) // once
    }

    @Test fun musicStillPlayingAtTheSecondLookIsLeftAlone() {
        calls.onMusic(true)
        calls.onSource("btphone")
        val token = calls.onSource("app")!!
        assertFalse(calls.check(token, musicActive = true))
        assertFalse(calls.recheck(token, musicActive = true))
        assertFalse(calls.looksAgain(token))
    }

    @Test fun musicStoppedAtTheFirstCheckHasNoSecondLook() {
        calls.onMusic(true)
        calls.onSource("btphone")
        val token = calls.onSource("app")!!
        assertTrue(calls.check(token, musicActive = false))
        assertFalse(calls.looksAgain(token))
        assertFalse(calls.recheck(token, musicActive = false))
    }

    @Test fun aNewCallBeforeTheSecondLookCancelsIt() {
        calls.onMusic(true)
        calls.onSource("btphone")
        val token = calls.onSource("app")!!
        assertFalse(calls.check(token, musicActive = true))
        calls.onSource("btphone")
        assertFalse(calls.recheck(token, musicActive = false))
    }

    @Test fun musicNotPlayingBeforeTheCallHasNoSecondLook() {
        calls.onMusic(true)
        calls.onSource("btphone")
        val first = calls.onSource("app")!!
        assertTrue(calls.check(first, musicActive = false))
        now += CallResume.RECENT_MS + 1
        calls.onSource("btphone")
        assertNull(calls.onSource("app"))
        assertFalse(calls.looksAgain(first))
    }
}
