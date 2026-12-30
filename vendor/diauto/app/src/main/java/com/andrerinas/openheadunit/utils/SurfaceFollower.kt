package com.andrerinas.openheadunit.utils

import android.os.Handler
import android.os.SystemClock
import kotlin.math.abs

/**
 * CarLink (#174): what the projection screen does when its surface has another size than before.
 *
 * Until a session is announced a new size is taken at once. After that the phone has to be told, so a size
 * counts only when it has stayed for [SessionShapePolicy.SETTLE_MS]: dragging a split window or a bar sliding in
 * sends one update, and none when the margins come out the same. A surface that is small because the keyboard
 * or picture-in-picture has the rest ([covered]) is no new size at all.
 */
class SurfaceFollower(
    private val handler: Handler,
    private val covered: () -> Boolean,
    private val inFront: () -> Boolean,
    /** Ends the session if the window now needs another one ([SessionShapePolicy]); true when it did. */
    private val reshaped: () -> Boolean,
    /** The size was taken into [HeadUnitScreenConfig]: remember it and draw with it. */
    private val adopted: (width: Int, height: Int) -> Unit,
    /** Sends the margins (left, top, right, bottom); false when no session runs that could take them. */
    private val tell: (margins: List<Int>) -> Boolean,
) {
    private var width = 0
    private var height = 0
    private var firstSeenMs = 0L
    private var changedMs = 0L
    /** A size reported since the phone was last up to date. */
    private var pending = false

    private val settled = Runnable { follow() }

    /** The view has a surface of this size: its first one, one that came back, or a resized one. */
    fun report(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val now = SystemClock.elapsedRealtime()
        if (firstSeenMs == 0L) firstSeenMs = now
        if (w != width || h != height) changedMs = now
        width = w
        height = h
        pending = true
        // The first size of a new view describes the picture already on the screen: draw with it at once.
        if (HeadUnitScreenConfig.sessionShape() == null || !HeadUnitScreenConfig.hasLiveSurface()) {
            if (!covered()) adopt()
        }
        check()
    }

    /** Looks again after a pause or once a session runs; does nothing when nothing was reported. */
    fun check() {
        handler.removeCallbacks(settled)
        if (pending) handler.postDelayed(settled, SessionShapePolicy.SETTLE_MS)
    }

    fun cancel() = handler.removeCallbacks(settled)

    /**
     * How long to hold back the announcement because the surface is smaller than its [windowW] x [windowH]
     * window and has only just got that size: something may still be letting go of the rest. 0 for a surface
     * that fills its window, which is nearly every one.
     */
    fun msUntilSteady(windowW: Int, windowH: Int): Long {
        val tolerance = HeadUnitScreenConfig.SURFACE_MISMATCH_TOLERANCE
        if (width == 0 || (abs(windowW - width) <= tolerance && abs(windowH - height) <= tolerance)) return 0
        val now = SystemClock.elapsedRealtime()
        if (now - firstSeenMs >= MAX_WAIT_MS) return 0
        return (changedMs + STEADY_MS - now).coerceAtLeast(0)
    }

    private fun adopt() {
        if (HeadUnitScreenConfig.surfaceMeasured(width, height)) adopted(width, height)
    }

    private fun follow() {
        if (!inFront() || covered()) return // still pending; leaving either state reports or checks again
        if (HeadUnitScreenConfig.sessionShape() == null) {
            adopt()
            pending = false
            return
        }
        if (reshaped()) return
        if (HeadUnitScreenConfig.isPassingClamp(width, height)) return
        adopt()
        val margins = HeadUnitScreenConfig.untoldMargins()
        if (margins != null) {
            if (!tell(margins)) return
            HeadUnitScreenConfig.marginsTold(margins)
        }
        pending = false
    }

    companion object {
        const val STEADY_MS = 300L
        const val MAX_WAIT_MS = 900L
    }
}
