package com.shilapi.xcertplay.media

/**
 * CarLink: new file. Decides when a video backlog is cleared by flushing the decoder instead of releasing
 * and rebuilding it (experiment `cp-video-flush`), and notices a flush that did not work.
 *
 * Only the backlog and queue-overflow causes flush: for the others (a stalled input, an invalid or oversize
 * frame) the decoder itself is suspect, so they keep the rebuild. A flush before the first shown frame can
 * discard the codec-specific data, so it waits for one. If frames are fed after a flush and nothing comes out
 * within [STALL_NS] of the first of them, the caller rebuilds and this policy turns flushing off for the rest
 * of the session. The clock starts at the first frame fed, not at the flush: the wait for the next keyframe
 * after a flush can take most of a second on its own. [onFlushed], [onFed] and [stalled] run on the worker,
 * [onOutput] on the output thread when `cp-video-output-thread` is on, so the fields are volatile.
 */
internal class VideoFlushPolicy(private val enabled: Boolean) {
    @Volatile private var disabled = false
    @Volatile private var pending = false
    @Volatile private var firstFedAtNs = 0L
    @Volatile private var fedSinceFlush = 0

    fun canFlush(cause: CarPlayVideoTrace.Cause, shownAFrame: Boolean): Boolean =
        enabled && !disabled && shownAFrame &&
            (cause == CarPlayVideoTrace.Cause.BACKLOG || cause == CarPlayVideoTrace.Cause.OVERFLOW)

    fun onFlushed() { fedSinceFlush = 0; firstFedAtNs = 0L; pending = true }

    fun onFed(nowNs: Long) {
        if (!pending) return
        if (fedSinceFlush == 0) firstFedAtNs = nowNs
        fedSinceFlush++ // worker only writer
    }

    fun onOutput() { pending = false }

    /** True when a flush has to be given up: frames went in and nothing came out. */
    fun stalled(nowNs: Long): Boolean = pending && fedSinceFlush >= MIN_FED && nowNs - firstFedAtNs >= STALL_NS

    /** The flush failed (an exception or [stalled]); the rest of the session rebuilds. */
    fun onFailed() { disabled = true; pending = false }

    val isDisabled get() = disabled

    companion object {
        const val MIN_FED = 4
        const val STALL_NS = 1_000_000_000L
    }
}
