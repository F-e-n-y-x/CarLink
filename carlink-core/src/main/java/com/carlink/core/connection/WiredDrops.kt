package com.carlink.core.connection

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Wired CarPlay sessions that started, lost the iPhone over USB and got it back by themselves
 * (CarPlayAdapter; a pulled cable is not one). That is what a port too weak for the iPhone's charging
 * looks like (#97), so Home then suggests offering less charging current: while connecting after
 * [NEEDED] within [WINDOW_MILLIS], and when a session that had one fails. Kept in memory only.
 *
 * DiPlay's own USB reset (WiredStuckReset: CarPlay was asked to start, then 8 s without a session) counts
 * too: every loss in #97's log was one, and Low cured that stereo. So the texts say that CarPlay
 * restarts, never that the cable or the port dropped.
 */
object WiredDrops {
    const val WINDOW_MILLIS = 10 * 60_000L
    private const val NEEDED = 2
    private val drops = ArrayDeque<Long>()
    private var inThisSession = false

    private val revision = MutableStateFlow(0)
    /** Moves when the drops are forgotten, so a screen that keeps its mapped state maps it again. */
    val changes: StateFlow<Int> = revision.asStateFlow()

    @Synchronized fun note(now: Long = SystemClock.elapsedRealtime()) {
        inThisSession = true
        drops.addLast(now)
        while (drops.size > NEEDED) drops.removeFirst()
    }

    /** A new connection request: only its own drops explain its failure ([suspected]). */
    @Synchronized fun newSession() { inThisSession = false }

    /** Whether a session that failed now points at the drops: it had one itself, or they were [repeated]. */
    @Synchronized fun suspected(now: Long = SystemClock.elapsedRealtime()): Boolean = inThisSession || repeated(now)

    @Synchronized fun repeated(now: Long = SystemClock.elapsedRealtime()): Boolean =
        drops.size == NEEDED && now - drops.first() <= WINDOW_MILLIS

    /** A new charging setting (AdvancedSettings `cp_usb_charging`): the old drops say nothing about it. */
    @Synchronized fun clear() {
        drops.clear()
        inThisSession = false
        revision.value++
    }
}
