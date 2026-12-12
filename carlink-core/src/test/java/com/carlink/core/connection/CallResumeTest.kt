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
}
