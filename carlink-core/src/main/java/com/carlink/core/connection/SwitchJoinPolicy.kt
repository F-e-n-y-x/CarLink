package com.carlink.core.connection

import com.carlink.core.settings.WirelessPath

/**
 * The join deadline right after the driver changed the connection type (Same Wi-Fi to Wi-Fi Direct
 * and back). The phone first has to leave the network it was on, which took it 15-20 s on the tablet
 * (2026-12-01): the first Auth came 2 s after the usual 15 s deadline had reset the group, and the
 * first one to three attempts after a switch failed. Built on the phone's usual deadline, which
 * already comes from its own recorded join times; a switch allows half as much again, at least
 * [FLOOR_MILLIS].
 */
object SwitchJoinPolicy {
    const val FLOOR_MILLIS = 25_000L
    const val CAP_MILLIS = 45_000L
    /** A switch counts only when the previous session ended this recently. */
    const val WINDOW_MILLIS = 120_000L

    data class Decision(val deadlineMillis: Long, val switchedFrom: WirelessPath?)

    fun decide(previous: WirelessPath?, endedAgoMillis: Long, path: WirelessPath?, usualMillis: Long): Decision {
        val switched = previous != null && path != null && previous != path && endedAgoMillis in 0..WINDOW_MILLIS
        if (!switched) return Decision(usualMillis, null)
        return Decision(maxOf(usualMillis, (usualMillis * 3 / 2).coerceIn(FLOOR_MILLIS, CAP_MILLIS)), previous)
    }
}
