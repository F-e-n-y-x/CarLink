package com.shilapi.xcertplay.media

import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger

/**
 * CarLink: #97 the iPhone reported that its music paused or plays again (iAP2 NowPlaying). A music buffer longer
 * than [MediaAudioBuffer.MOST_STABLE_MILLIS] drops what it still holds at a pause, so the pause is heard at once
 * rather than seconds later, and holds back the music the iPhone still sends after it until it plays again.
 * What the dropped buffer had not played yet is [keep]t, and played first when the iPhone plays on from where it
 * paused, so a pause loses nothing, also when the iPhone closed the stream in between.
 */
object PhonePausedMusic {
    private val count = AtomicInteger()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    /** How many pauses were reported; a renderer compares it with the number it last saw. */
    val pauses: Int get() = count.get()

    /** Whether the last report was a pause. */
    @Volatile var isPaused = false
        private set

    /** Called on the thread that reports the pause, once [pauses] counts it, so a renderer can stop its sound at once. */
    fun listen(listener: () -> Unit) { listeners.add(listener) }

    fun unlisten(listener: () -> Unit) { listeners.remove(listener) }

    /** Where the last pause was reported: its title and position (NowPlaying elapsed time), when known. */
    @Volatile var pausedTitle: String? = null
        private set
    @Volatile var pausedAtMillis: Long? = null
        private set
    @Volatile var playingAtMillis: Long? = null
        private set

    /**
     * Whether the last play went on from where the last pause was: the same title, and a position within
     * [RESUME_IN_PLACE_MILLIS] of the pause's (an app may step back a little). A skip, a seek or another
     * title while paused plays something else, so the music kept at the pause is not played.
     */
    @Volatile var resumesInPlace = false
        private set

    fun paused(title: String? = null, positionMillis: Long? = null) {
        pausedTitle = title
        pausedAtMillis = positionMillis
        resumesInPlace = false
        isPaused = true
        count.incrementAndGet()
        listeners.forEach { runCatching { it() } }
    }

    fun playing(title: String? = null, positionMillis: Long? = null) {
        playingAtMillis = positionMillis
        val at = pausedAtMillis
        resumesInPlace = isPaused && title == pausedTitle &&
            (at == null || positionMillis == null || kotlin.math.abs(at - positionMillis) <= RESUME_IN_PLACE_MILLIS)
        isPaused = false
    }

    /** Music a pause dropped before it was heard: 16-bit PCM in the renderer's format. */
    class Kept(val pcm: ByteArray, val sampleRate: Int, val frameBytes: Int, val pause: Int, val atNanos: Long)

    @Volatile private var kept: Kept? = null

    /** A renderer dropped this at pause number [Kept.pause]; it replaces anything kept before. */
    fun keep(music: Kept) { kept = music }

    fun forgetKept() { kept = null }

    /** What the last pause kept, for a renderer of this format, unless a later pause came or it is too old. */
    fun keptFor(sampleRate: Int, frameBytes: Int, nowNanos: Long): Kept? = kept?.takeIf {
        it.pause == pauses && it.sampleRate == sampleRate && it.frameBytes == frameBytes &&
            nowNanos - it.atNanos in 0..KEPT_MAX_AGE_NANOS
    }

    /** Takes it: it is played once. */
    fun takeKept(sampleRate: Int, frameBytes: Int, nowNanos: Long): Kept? =
        keptFor(sampleRate, frameBytes, nowNanos).also { kept = null }

    const val RESUME_IN_PLACE_MILLIS = 4_000L
    const val KEPT_MAX_AGE_NANOS = 3_600_000_000_000L
}
