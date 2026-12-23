package com.carlink.core.connection

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Wired CarPlay sessions that started, lost the iPhone over USB and got it back by themselves
 * (CarPlayAdapter; a pulled cable is not one). [NEEDED] within [WINDOW_MILLIS] is what a port too weak for the iPhone's
 * charging looks like (#97), so Home then suggests offering less charging current. Kept in memory only.
 */
object WiredDrops {
    const val WINDOW_MILLIS = 10 * 60_000L
    private const val NEEDED = 2
    private val drops = ArrayDeque<Long>()

    private val revision = MutableStateFlow(0)
    /** Moves when the drops are forgotten, so a screen that keeps its mapped state maps it again. */
    val changes: StateFlow<Int> = revision.asStateFlow()

    @Synchronized fun note(now: Long = SystemClock.elapsedRealtime()) {
        drops.addLast(now)
        while (drops.size > NEEDED) drops.removeFirst()
    }

    @Synchronized fun repeated(now: Long = SystemClock.elapsedRealtime()): Boolean =
        drops.size == NEEDED && now - drops.first() <= WINDOW_MILLIS

    /** A new charging setting (AdvancedSettings `cp_usb_charging`): the old drops say nothing about it. */
    @Synchronized fun clear() {
        drops.clear()
        revision.value++
    }
}
