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

    /**
     * Where the last pause was: its title, and the first position (NowPlaying elapsed time) the iPhone reported
     * with or after the pause report. NowPlaying updates are incremental, so an older position is not used.
     */
    @Volatile var pausedTitle: String? = null
        private set
    @Volatile var pausedAtMillis: Long? = null
        private set
    /** The first position reported with or after the play report. */
    @Volatile var playingAtMillis: Long? = null
        private set

    /** Whether [resumesInPlace] is decided: a position came with or after the last play report (#190 review). */
    @Volatile var resumeKnown = false
        private set

    /**
     * Whether the last play went on from where the last pause was: the same title, and a position within
     * [RESUME_IN_PLACE_MILLIS] of the pause's (an app may step back a little). A skip, a seek or another
     * title while paused plays something else, and a missing position (live radio) counts as moved, so the
     * music kept at the pause is not played.
     */
    @Volatile var resumesInPlace = false
        private set

    /** [positionMillis]: the position this NowPlaying update carried, or null when it carried none. */
    fun paused(title: String? = null, positionMillis: Long? = null, nowNanos: Long = System.nanoTime()) {
        synchronized(this) { pausedLocked(title, positionMillis, nowNanos) }
        listeners.forEach { runCatching { it() } }
    }

    private fun pausedLocked(title: String?, positionMillis: Long?, nowNanos: Long) {
        // A play judged moved (a seek, a skip) left the kept music behind for good (#190 review).
        val movedSincePause = !isPaused && resumeKnown && !resumesInPlace
        nowTitle = title
        pausedTitle = title
        pausedAtMillis = positionMillis
        playingAtMillis = null
        resumesInPlace = false
        resumeKnown = false
        isPaused = true
        pausedAtNanos = nowNanos
        val pause = count.incrementAndGet()
        // Spotify, and the iPhone for Siri and calls, close the music stream just before they report the pause:
        // what that stream had not played is this pause's (final21 tablet test, 2026-12-23).
        // Not after a skip: the stream closed for the next title, and the pause is that title's (#190 review).
        kept?.takeIf { it.pause == BEFORE_PAUSE }?.let {
            val claimed = nowNanos - it.atNanos in 0..CLOSED_BEFORE_PAUSE_NANOS && sameTitle(it.title, title)
            kept = if (claimed) it.forPause(pause) else null
        }
        // Played and paused again before the kept music was played: it is still this pause's (#190 review).
        kept?.takeIf { it.pause == pause - 1 }?.let { kept = if (movedSincePause) null else it.forPause(pause) }
    }

    /** Different only when both are known: an update without a title says nothing about it. */
    private fun sameTitle(a: String?, b: String?) = a == null || b == null || a == b

    /** CarLink: #97 every NowPlaying update: the title as it stands, for the music a closing stream keeps. */
    @Synchronized fun nowPlaying(title: String?) { nowTitle = title }

    /** The NowPlaying title as it stands; a closing stream takes it for the music it keeps. */
    @Volatile var nowTitle: String? = null
        private set

    /** [positionMillis]: the position this NowPlaying update carried, or null; then the next one decides. */
    @Synchronized fun playing(title: String? = null, positionMillis: Long? = null) {
        nowTitle = title
        playingAtMillis = null
        resumesInPlace = false
        resumeKnown = false
        isPaused = false
        if (positionMillis != null) decide(title, positionMillis)
    }

    /** A NowPlaying update without a play or pause change carried [positionMillis]; [title] as it stands now. */
    @Synchronized fun position(title: String?, positionMillis: Long) {
        if (isPaused) {
            // Only the position: a title that changed while paused is a skip, never where the pause was (#190 review).
            if (pausedAtMillis == null) pausedAtMillis = positionMillis
        } else if (!resumeKnown) {
            decide(title, positionMillis)
        }
    }

    private fun decide(title: String?, positionMillis: Long) {
        playingAtMillis = positionMillis
        val at = pausedAtMillis
        // The title the music was kept with: an update while paused cannot change it (#190 review).
        val keptTitle = kept?.title ?: pausedTitle
        resumesInPlace = at != null && title == keptTitle && title == pausedTitle &&
            kotlin.math.abs(at - positionMillis) <= RESUME_IN_PLACE_MILLIS && !startsATrack(positionMillis, at)
        resumeKnown = true
    }

    /**
     * The CarPlay session ended: a reconnect, or another iPhone, starts with nothing paused and nothing kept
     * (#190 review). [pauses] keeps counting, so a renderer never takes this for a new pause.
     */
    @Synchronized fun sessionEnded() {
        nowTitle = null
        isPaused = false
        pausedTitle = null
        pausedAtMillis = null
        playingAtMillis = null
        resumesInPlace = false
        resumeKnown = false
        kept = null
    }

    /** Music a pause dropped before it was heard: 16-bit PCM in the renderer's format. */
    class Kept(val pcm: ByteArray, val sampleRate: Int, val frameBytes: Int, val pause: Int, val atNanos: Long,
        /** The title it was kept with; set by [keep] and [keepBeforePause], never changed after. */
        val title: String? = null) {
        internal fun forPause(pause: Int) = Kept(pcm, sampleRate, frameBytes, pause, atNanos, title)
    }

    @Volatile private var kept: Kept? = null

    /**
     * A renderer dropped this at pause number [Kept.pause], with that pause's title. Music still kept for the same
     * pause comes first: it was not played before the iPhone paused again (#190 review).
     */
    @Synchronized fun keep(music: Kept) {
        val earlier = kept?.takeIf { it.pause == music.pause && it.sampleRate == music.sampleRate && it.frameBytes == music.frameBytes }
        val title = earlier?.title ?: pausedTitle
        kept = Kept((earlier?.pcm ?: ByteArray(0)) + music.pcm, music.sampleRate, music.frameBytes, music.pause, music.atNanos, title)
    }

    /**
     * A music stream closed while playing: what it had not played, marked [BEFORE_PAUSE]. It becomes the next
     * pause's only if that is reported within [CLOSED_BEFORE_PAUSE_NANOS]; a stream closed for another reason
     * (the next track) is never followed by one, and its music is never played.
     */
    @Synchronized fun keepBeforePause(pcm: ByteArray, sampleRate: Int, frameBytes: Int, nowNanos: Long,
        title: String? = nowTitle): Boolean {
        // [title]: as it stood at the close. Read later, a skip's title could have come in between (#190 review).
        if (!isPaused) {
            kept = Kept(pcm, sampleRate, frameBytes, BEFORE_PAUSE, nowNanos, title)
            return true
        }
        // The pause came while the stream closed: no drop keeps this, the stream had stopped listening (ADB
        // tablet test: the report 17 ms after the close). Its music is that pause's, unless it kept its own.
        val pause = pauses
        if (kept?.pause == pause || nowNanos - pausedAtNanos !in 0..CLOSED_BEFORE_PAUSE_NANOS) return false
        if (!sameTitle(title, pausedTitle)) return false // closed for a skip: the pause is the next title's
        kept = Kept(pcm, sampleRate, frameBytes, pause, nowNanos, title ?: pausedTitle)
        return true
    }

    @Volatile private var pausedAtNanos = 0L

    @Synchronized fun forgetKept() { kept = null }

    /** What the last pause kept, for a renderer of this format, unless a later pause came or it is too old. */
    fun keptFor(sampleRate: Int, frameBytes: Int, nowNanos: Long): Kept? = kept?.takeIf {
        it.pause == pauses && it.sampleRate == sampleRate && it.frameBytes == frameBytes &&
            nowNanos - it.atNanos in 0..KEPT_MAX_AGE_NANOS
    }

    /** Takes it: it is played once. */
    @Synchronized fun takeKept(sampleRate: Int, frameBytes: Int, nowNanos: Long): Kept? =
        keptFor(sampleRate, frameBytes, nowNanos).also { kept = null }

    const val RESUME_IN_PLACE_MILLIS = 4_000L

    /**
     * A skip while paused: the iPhone reports "playing" at the next track's start about a second before its title.
     * A resume in place never goes back to a track's start ([TRACK_START_MILLIS]) from a pause more than
     * [STEP_BACK_MILLIS] later, so that counts as moved even while the title is still the old one (#97).
     */
    const val TRACK_START_MILLIS = 2_000L
    const val STEP_BACK_MILLIS = 1_000L

    private fun startsATrack(at: Long, pausedAt: Long) = at < TRACK_START_MILLIS && pausedAt - at > STEP_BACK_MILLIS
    /** [Kept.pause] of music a stream kept when it closed, until a pause report claims it. */
    const val BEFORE_PAUSE = -1
    /** Spotify and Siri reported the pause 0.2 to 0.6 s after the stream closed. */
    const val CLOSED_BEFORE_PAUSE_NANOS = 1_500_000_000L
    const val KEPT_MAX_AGE_NANOS = 3_600_000_000_000L
}
