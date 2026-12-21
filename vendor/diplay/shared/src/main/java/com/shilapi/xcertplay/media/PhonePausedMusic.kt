package com.shilapi.xcertplay.media

import java.util.concurrent.atomic.AtomicInteger

/**
 * CarLink: #97 the iPhone reported that its music paused (iAP2 NowPlaying). A music buffer longer than
 * [MediaAudioBuffer.MOST_STABLE_MILLIS] drops what it still holds, so the pause is heard at once rather
 * than seconds later.
 */
object PhonePausedMusic {
    private val count = AtomicInteger()

    /** How many pauses were reported; a renderer compares it with the number it last saw. */
    val pauses: Int get() = count.get()

    fun paused() {
        count.incrementAndGet()
    }
}
