package com.carlink.core.entry

/**
 * When [UsbWatcher] looks at the USB list again after start-up, a wake or Home. A head unit's USB
 * controller can list a phone left plugged in across ignition seconds after CarLink starts, so
 * one scan missed it (from buckydajunior's fork, da52e22). Bounded: never a permanent poll.
 */
internal object UsbRescanPolicy {
    /** Gaps between scans: at 0.5, 1.5, 3, 5, 10, 20 and 30 s after the first one. */
    val DELAYS_MILLIS = longArrayOf(500, 1_000, 1_500, 2_000, 5_000, 10_000, 10_000)

    /** The wait before scan [step] (0 = first rescan), or null to stop: a phone is listed, a session runs, or the time is up. */
    fun nextDelay(step: Int, phoneListed: Boolean, sessionActive: Boolean): Long? =
        if (phoneListed || sessionActive) null else DELAYS_MILLIS.getOrNull(step)
}
