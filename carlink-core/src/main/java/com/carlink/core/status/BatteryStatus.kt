package com.carlink.core.status

/** Whose battery a chip shows; the order here is the order on Home's status strip. */
enum class BatterySource { CAR, PHONE, DEVICE }

data class BatteryReading(val source: BatterySource, val percent: Int, val charging: Boolean)

enum class BatteryLevel { NORMAL, LOW, CRITICAL }

/** Pure rules for Home's battery chips: what counts as a reading, which are shown, and how they look. */
object BatteryStatus {
    const val LOW_PERCENT = 20
    const val CRITICAL_PERCENT = 10

    /** Warn at 20 % or less, error at 10 % or less. */
    fun level(percent: Int): BatteryLevel = when {
        percent <= CRITICAL_PERCENT -> BatteryLevel.CRITICAL
        percent <= LOW_PERCENT -> BatteryLevel.LOW
        else -> BatteryLevel.NORMAL
    }

    fun text(percent: Int) = "$percent%"

    /** A percent from any source; anything outside 0..100 (Android's -1 "unknown") is no reading. */
    fun clamp(percent: Int?): Int? = percent?.takeIf { it in 0..100 }

    fun car(percent: Double?, charging: Boolean): BatteryReading? =
        percent?.takeIf { it.isFinite() && it in 0.0..100.0 }?.let { BatteryReading(BatterySource.CAR, Math.round(it).toInt(), charging) }

    fun phone(percent: Int?, charging: Boolean = false): BatteryReading? =
        clamp(percent)?.let { BatteryReading(BatterySource.PHONE, it, charging) }

    /**
     * This device from ACTION_BATTERY_CHANGED. A head unit has no battery: it reports present=false,
     * or a made-up level with no scale or no voltage. Those give null, so no chip.
     */
    fun device(level: Int, scale: Int, present: Boolean, voltageMv: Int, charging: Boolean): BatteryReading? {
        if (!present || scale <= 0 || level < 0 || voltageMv <= 0) return null
        return clamp(level * 100 / scale)?.let { BatteryReading(BatterySource.DEVICE, it, charging) }
    }

    /** At most one chip per source, in strip order (car, phone, this device). */
    fun visible(readings: List<BatteryReading?>): List<BatteryReading> =
        readings.filterNotNull().distinctBy { it.source }.sortedBy { it.source.ordinal }
}
