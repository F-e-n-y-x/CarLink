package com.carlink.core.connection.aa

/**
 * Plays the music again after the phone's voice assistant, when the phone does not do it by itself.
 *
 * On the Changan CS75 Plus 2023 the phone stopped the music for the assistant and played
 * it again only when the driver pressed play or Next. Only music the phone itself paused within
 * [RECENT_MS] before the assistant started is played again (it pauses just before it announces the
 * assistant). Music still playing when the assistant started and paused later is left paused: the
 * driver may have asked for that ("pause the music"). [RESUME_DELAY_MS] after the assistant
 * stops, play is pressed once unless the phone has reported playing again. Music that was paused before
 * the assistant is left paused.
 *
 * A phone that paused for the assistant and was then asked to "stop the music" looks the same from here,
 * and play would undo it. So this runs only when the driver switched it on
 * ([com.carlink.core.settings.UnifiedSettings.resumeAfterAssistant], off by default).
 */
class VoiceResume(private val clock: () -> Long) {
    private var playing = false
    private var stoppedAt = Long.MIN_VALUE / 2
    private var pausedForVoice = false
    private var generation = 0

    @Synchronized
    fun onPhonePlaying(now: Boolean) {
        if (playing && !now) stoppedAt = clock()
        playing = now
    }

    /** The assistant started or stopped; at a stop worth a check, the token [check] needs. */
    @Synchronized
    fun onVoice(started: Boolean): Int? {
        generation++
        if (started) {
            pausedForVoice = !playing && clock() - stoppedAt <= RECENT_MS
            return null
        }
        return if (pausedForVoice) generation else null
    }

    /** Whether to press play now; called once, [RESUME_DELAY_MS] after the stop that returned [token]. */
    @Synchronized
    fun check(token: Int): Boolean {
        if (token != generation) return false
        val press = pausedForVoice && !playing
        pausedForVoice = false
        return press
    }

    @Synchronized
    fun onSessionEnded() {
        generation++
        playing = false
        pausedForVoice = false
        stoppedAt = Long.MIN_VALUE / 2
    }

    companion object {
        const val RECENT_MS = 3_000L
        /** Long enough for a phone that resumes by itself to say so first. */
        const val RESUME_DELAY_MS = 2_500L
    }
}
