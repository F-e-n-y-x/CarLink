package com.shilapi.xcertplay.media

import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger

/**
 * CarLink: #97 the iPhone reported that its music paused or plays again (iAP2 NowPlaying). A music buffer longer
 * than [MediaAudioBuffer.MOST_STABLE_MILLIS] drops what it still holds at a pause, so the pause is heard at once
 * rather than seconds later, and holds back the music the iPhone still sends after it until it plays again.
 */
object PhonePausedMusic {
    private val count = AtomicInteger()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    /** How many pauses were reported; a renderer compares it with the number it last saw. */
    val pauses: Int get() = count.get()

    /** Whether the last report was a pause. */
    @Volatile var isPaused = false
        private set

    /** Called on the thread that reports the pause, before [pauses] counts it, so a renderer can stop its sound at once. */
    fun listen(listener: () -> Unit) { listeners.add(listener) }

    fun unlisten(listener: () -> Unit) { listeners.remove(listener) }

    fun paused() {
        isPaused = true
        listeners.forEach { runCatching { it() } }
        count.incrementAndGet()
    }

    fun playing() {
        isPaused = false
    }
}
