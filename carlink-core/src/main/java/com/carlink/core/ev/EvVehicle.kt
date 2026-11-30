package com.carlink.core.ev

import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * One reading of the car's traction battery (BYD: DiPlay's `BydBatteryStatus`). [remainingWh] is
 * null on cars that report the percentage only (BYD CAN protocol). [takenAtMillis] is
 * `SystemClock.elapsedRealtime()`, the same clock in every process.
 */
data class EvReading(
    val percent: Double,
    val remainingWh: Long?,
    val rangeKm: Int,
    val charging: Boolean,
    val takenAtMillis: Long,
) {
    /** The energy Maps is told: the dash's percentage of [capacityWh], so Maps' % (energy ÷ capacity) matches it. */
    fun energyWh(capacityWh: Long): Long =
        (capacityWh * percent.coerceIn(0.0, 100.0) / 100).roundToLong().coerceIn(1L, capacityWh)
}

/**
 * The car's physical parameters for the energy model. Road load
 * F(v) = [roadLoadA] + [roadLoadB]·v + [roadLoadC]·v² (N, v in m/s).
 */
data class EvProfile(
    val massKg: Int,
    val roadLoadA: Float,
    val roadLoadB: Float,
    val roadLoadC: Float,
    /** Peak DC charging power, charger side. */
    val dcPeakW: Int,
    /** On-board charger: the most an AC charger gives. */
    val acMaxW: Int,
) {
    companion object {
        private const val GRAVITY = 9.81f
        /** Rolling resistance of EV tyres. */
        private const val ROLLING = 0.009f
        /** Speed-proportional losses (tyres, bearings), N per m/s. */
        private const val LINEAR = 1.5f

        /** A profile from published figures: A from mass and rolling resistance, C = ½·ρ·Cd·frontal area. */
        fun of(massKg: Int, dragCoefficient: Float, frontalAreaM2: Float, dcPeakKw: Int, acMaxKw: Int) = EvProfile(
            massKg = massKg,
            roadLoadA = massKg * GRAVITY * ROLLING,
            roadLoadB = LINEAR,
            roadLoadC = 0.5f * EnergyModel.AIR_DENSITY * dragCoefficient * frontalAreaM2,
            dcPeakW = dcPeakKw * 1000,
            acMaxW = acMaxKw * 1000,
        )
    }
}

/**
 * The car model the driver picked, for the energy model and the battery size (BYD sells most models
 * with two packs, and the body, not the pack, sets the drag). Figures are published ones and
 * estimates: usable pack, curb weight, drag coefficient, frontal area, DC peak, on-board charger.
 * [AUTOMATIC] learns the pack from the car ([EvCapacity]) and uses a conservative SUV body.
 */
enum class EvCarModel(val label: String, val capacityKwh: Double?, val profile: EvProfile?) {
    AUTOMATIC("Automatic", null, null),
    DOLPHIN_45("BYD Dolphin 44.9 kWh", 44.9, EvProfile.of(1405, 0.29f, 2.30f, 60, 7)),
    DOLPHIN_60("BYD Dolphin 60.4 kWh", 60.4, EvProfile.of(1658, 0.29f, 2.30f, 88, 11)),
    ATTO2_45("BYD Atto 2 45.1 kWh", 45.1, EvProfile.of(1505, 0.29f, 2.40f, 65, 11)),
    ATTO2_65("BYD Atto 2 64.8 kWh", 64.8, EvProfile.of(1650, 0.29f, 2.40f, 85, 11)),
    ATTO3_50("BYD Atto 3 49.9 kWh", 49.9, EvProfile.of(1680, 0.29f, 2.55f, 70, 7)),
    ATTO3_60("BYD Atto 3 60.5 kWh", 60.5, EvProfile.of(1750, 0.29f, 2.55f, 88, 11)),
    SEAL_61("BYD Seal 61.4 kWh", 61.4, EvProfile.of(1885, 0.22f, 2.35f, 110, 11)),
    SEAL_82("BYD Seal 82.5 kWh", 82.5, EvProfile.of(2150, 0.22f, 2.35f, 150, 11)),
    SEAL_U_72("BYD Seal U 71.8 kWh", 71.8, EvProfile.of(2010, 0.32f, 2.70f, 115, 11)),
    SEAL_U_87("BYD Seal U 87.0 kWh", 87.0, EvProfile.of(2100, 0.32f, 2.70f, 140, 11)),
    SEALION7_82("BYD Sealion 7 82.5 kWh", 82.5, EvProfile.of(2225, 0.28f, 2.75f, 150, 11)),
    SEALION7_91("BYD Sealion 7 91.3 kWh", 91.3, EvProfile.of(2340, 0.28f, 2.75f, 230, 11)),
    HAN_85("BYD Han 85.4 kWh", 85.4, EvProfile.of(2100, 0.23f, 2.40f, 120, 11)),
    TANG_109("BYD Tang 108.8 kWh", 108.8, EvProfile.of(2560, 0.30f, 2.90f, 170, 11)),
    ;

    val capacityWh: Long? get() = capacityKwh?.let { (it * 1000).roundToLong() }

    /** This model's profile, or for [AUTOMATIC] a conservative one sized by the learned pack. */
    fun profileFor(capacityWh: Long): EvProfile = profile ?: when {
        capacityWh < 55_000 -> ATTO3_50.profile!!
        capacityWh <= 75_000 -> ATTO3_60.profile!!
        else -> SEALION7_82.profile!!
    }

    companion object {
        fun fromName(name: String?): EvCarModel = entries.firstOrNull { it.name == name } ?: AUTOMATIC
    }
}

/**
 * The car's charging inlets. [androidAuto] are Android Auto's wire numbers (EvConnectorType), which
 * differ from AOSP's VHAL numbers: J1772 1, Mennekes (Type 2) 2, CHAdeMO 3, CCS1 4, CCS2 5, GB/T 9.
 * Values above 9 are newer, and older receivers reject them, so none are used.
 */
enum class EvPlugs(val androidAuto: IntArray) {
    CCS2_TYPE2(intArrayOf(5, 2)),
    GB_T(intArrayOf(9)),
    CCS1_J1772(intArrayOf(4, 1)),
    ;

    companion object {
        fun fromName(name: String?): EvPlugs = entries.firstOrNull { it.name == name } ?: CCS2_TYPE2
    }
}

/**
 * The pack size learned from the car (remaining kWh ÷ %), for [EvCarModel.AUTOMATIC]. Only
 * readings at [MIN_PERCENT] or above count: below that, the rounding of the percentage makes the
 * quotient jumpy. Each new estimate moves the saved one by [WEIGHT], so one odd reading does not
 * move the plan.
 */
object EvCapacity {
    const val MIN_PERCENT = 50.0
    const val MIN_WH = 10_000L
    const val MAX_WH = 200_000L
    private const val WEIGHT = 0.2

    /** The saved estimate updated with [reading], or [saved] unchanged when the reading cannot tell. */
    fun learn(saved: Long?, reading: EvReading): Long? {
        val remaining = reading.remainingWh ?: return saved
        if (reading.percent < MIN_PERCENT || reading.percent > 100.0) return saved
        val estimate = remaining / (reading.percent / 100)
        if (estimate < MIN_WH || estimate > MAX_WH) return saved
        return if (saved == null) estimate.roundToLong() else (saved + (estimate - saved) * WEIGHT).roundToLong()
    }

    /** The capacity to announce: the chosen model's pack, else the learned one, else none. */
    fun forModel(model: EvCarModel, learned: Long?): Long? =
        model.capacityWh ?: learned?.takeIf { it in MIN_WH..MAX_WH }

    /** Rounded for logs and the settings line. */
    fun kwh(wh: Long): String = String.format(java.util.Locale.ROOT, "%.1f", (wh / 100.0).roundToInt() / 10.0)
}

/**
 * Debug builds only (the app's debug-only receiver sets it; nothing in a release build does): a
 * fixed reading that replaces the car's and skips the BYD check, so a tablet and an Android phone
 * can show whether Google Maps takes the energy model.
 */
object EvDebugReading {
    @Volatile var reading: EvReading? = null
}
