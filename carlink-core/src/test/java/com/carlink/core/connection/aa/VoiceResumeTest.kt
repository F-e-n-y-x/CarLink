package com.carlink.core.connection.aa

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceResumeTest {
    private var now = 100_000L
    private val voice = VoiceResume { now }

    @Test fun musicPausedForTheAssistantIsPlayedAgain() {
        voice.onPhonePlaying(true)
        now += 60_000
        voice.onPhonePlaying(false) // the phone pauses just before it announces the assistant
        now += 10
        assertNull(voice.onVoice(true))
        now += 3_000
        val token = voice.onVoice(false)!!
        now += VoiceResume.RESUME_DELAY_MS
        assertTrue(voice.check(token))
        assertFalse(voice.check(token)) // once
    }

    @Test fun musicThePhonePlaysAgainByItselfIsLeftAlone() {
        voice.onPhonePlaying(true)
        voice.onVoice(true)
        voice.onPhonePlaying(false)
        val token = voice.onVoice(false)!!
        voice.onPhonePlaying(true)
        assertFalse(voice.check(token))
    }

    @Test fun musicPausedBeforeTheAssistantStaysPaused() {
        voice.onPhonePlaying(true)
        voice.onPhonePlaying(false)
        now += VoiceResume.RECENT_MS + 1
        voice.onVoice(true)
        assertNull(voice.onVoice(false))
    }

    @Test fun aNewAssistantOrTheSessionEndingCancelsThePress() {
        voice.onPhonePlaying(true)
        voice.onVoice(true)
        val token = voice.onVoice(false)!!
        voice.onVoice(true)
        assertFalse(voice.check(token))

        voice.onPhonePlaying(true)
        voice.onVoice(true)
        val second = voice.onVoice(false)!!
        voice.onSessionEnded()
        assertFalse(voice.check(second))
    }
}
