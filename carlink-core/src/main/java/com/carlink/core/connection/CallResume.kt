package com.carlink.core.connection

/**
 * Plays the music again after a phone call on FCE head units (Changan CS75 Plus 2023), when the phone
 * does not do it by itself.
 *
 * A CS75 Plus 2023 log: during a call the car's source is `btphone`; after it the car went back to CarLink's
 * source within two seconds, but the phone left the music stopped until the driver pressed Previous or
 * Next. Music counts as playing before the call when it played at the call's start or within
 * [RECENT_MS] before (the phone stops it a moment after the car switches). [RESUME_DELAY_MS] after the
 * call ends, play is pressed once unless the music plays again by itself. A call that follows another
 * one before the check moves the check to its own end. Music stopped before the call stays stopped.
 */
class CallResume(private val clock: () -> Long) {
    private var inCall = false
    private var wasPlaying = false
    private var lastMusicAt = Long.MIN_VALUE / 2
    private var generation = 0

    /** Whether music plays now, at each look (every second). */
    @Synchronized
    fun onMusic(active: Boolean) {
        if (active) lastMusicAt = clock()
    }

    /** The car's source now; at a call's end worth a check, the token [check] needs. A failed read (null) changes nothing. */
    @Synchronized
    fun onSource(source: String?): Int? {
        if (source == null) return null
        val call = source?.trim()?.lowercase() == CALL_SOURCE
        if (call) {
            if (!inCall) {
                inCall = true
                // A pending check from an earlier call keeps its "was playing".
                wasPlaying = wasPlaying || clock() - lastMusicAt <= RECENT_MS
                generation++
            }
            return null
        }
        if (!inCall) return null
        inCall = false
        generation++
        return if (wasPlaying) generation else null
    }

    /** Whether to press play now; called once, [RESUME_DELAY_MS] after the call end that returned [token]. */
    @Synchronized
    fun check(token: Int, musicActive: Boolean): Boolean {
        if (token != generation || inCall) return false
        val press = wasPlaying && !musicActive
        wasPlaying = false
        return press
    }

    companion object {
        const val CALL_SOURCE = "btphone"
        const val RECENT_MS = 3_000L
        const val RESUME_DELAY_MS = 2_500L
    }
}
