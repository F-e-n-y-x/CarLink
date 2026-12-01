package com.shilapi.xcertplay.media

/**
 * CarLink: new file. Decides when a video backlog is cleared by flushing the decoder instead of releasing
 * and rebuilding it (experiment `cp-video-flush`), and notices a flush that did not work.
 *
 * Only the backlog and queue-overflow causes flush: for the others (a stalled input, an invalid or oversize
 * frame) the decoder itself is suspect, so they keep the rebuild. A flush before the first shown frame can
 * discard the codec-specific data, so it waits for one. If frames are fed after a flush and nothing comes out
 * within [STALL_NS], the caller rebuilds and this policy turns flushing off for the rest of the session.
 * Worker thread only.
 */
internal class VideoFlushPolicy(private val enabled: Boolean) {
    private var disabled = false
    private var pending = false
    private var flushedAtNs = 0L
    private var fedSinceFlush = 0

    fun canFlush(cause: CarPlayVideoTrace.Cause, shownAFrame: Boolean): Boolean =
        enabled && !disabled && shownAFrame &&
            (cause == CarPlayVideoTrace.Cause.BACKLOG || cause == CarPlayVideoTrace.Cause.OVERFLOW)

    fun onFlushed(nowNs: Long) { pending = true; flushedAtNs = nowNs; fedSinceFlush = 0 }

    fun onFed() { if (pending) fedSinceFlush++ }

    fun onOutput() { pending = false }

    /** True when a flush has to be given up: frames went in and nothing came out. */
    fun stalled(nowNs: Long): Boolean = pending && fedSinceFlush >= MIN_FED && nowNs - flushedAtNs >= STALL_NS

    /** The flush failed (an exception or [stalled]); the rest of the session rebuilds. */
    fun onFailed() { disabled = true; pending = false }

    val isDisabled get() = disabled

    companion object {
        const val MIN_FED = 4
        const val STALL_NS = 1_000_000_000L
    }
}
