package com.carlink.core.connection.aa

/**
 * Plays the music again after the phone's voice assistant, when the phone does not do it by itself.
 *
 * On the Changan CS75 Plus 2023 the phone stopped the music for the assistant and played
 * it again only when the driver pressed play or Next. Music counts as playing before the assistant
 * when the phone's last report said so, or said "paused" within [RECENT_MS] of the assistant starting
 * (the phone pauses just before it announces the assistant). [RESUME_DELAY_MS] after the assistant
 * stops, play is pressed once unless the phone has reported playing again. Music that was paused before
 * the assistant is left paused.
 */
class VoiceResume(private val clock: () -> Long) {
    private var playing = false
    private var stoppedAt = Long.MIN_VALUE / 2
    private var wasPlaying = false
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
            wasPlaying = playing || clock() - stoppedAt <= RECENT_MS
            return null
        }
        return if (wasPlaying) generation else null
    }

    /** Whether to press play now; called once, [RESUME_DELAY_MS] after the stop that returned [token]. */
    @Synchronized
    fun check(token: Int): Boolean {
        if (token != generation) return false
        val press = wasPlaying && !playing
        wasPlaying = false
        return press
    }

    @Synchronized
    fun onSessionEnded() {
        generation++
        playing = false
        wasPlaying = false
        stoppedAt = Long.MIN_VALUE / 2
    }

    companion object {
        const val RECENT_MS = 3_000L
        /** Long enough for a phone that resumes by itself to say so first. */
        const val RESUME_DELAY_MS = 2_500L
    }
}
