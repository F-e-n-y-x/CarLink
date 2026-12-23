package com.carlink.core.connection

import android.os.SystemClock

/**
 * Wired CarPlay sessions that started and then lost the iPhone over USB. One may be the driver
 * pulling the cable; [NEEDED] within [WINDOW_MILLIS] is what a port too weak for the iPhone's
 * charging looks like (#97), so Home then suggests offering less charging current. Kept in memory only.
 */
object WiredDrops {
    const val WINDOW_MILLIS = 10 * 60_000L
    private const val NEEDED = 2
    private val drops = ArrayDeque<Long>()

    @Synchronized fun note(now: Long = SystemClock.elapsedRealtime()) {
        drops.addLast(now)
        while (drops.size > NEEDED) drops.removeFirst()
    }

    @Synchronized fun repeated(now: Long = SystemClock.elapsedRealtime()): Boolean =
        drops.size == NEEDED && now - drops.first() <= WINDOW_MILLIS

    @Synchronized fun clear() = drops.clear()
}
