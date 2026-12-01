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
    /** Outside °C from the car, or null when it does not report one. */
    val outsideC: Int? = null,
    /** The pack's state of health, %, or null when the car does not report one. */
    val sohPercent: Int? = null,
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

        /** A profile from published figures: A from mass and rolling resistance, C = ½·ρ·Cd·A. */
        fun of(massKg: Int, dragAreaM2: Float, dcPeakKw: Int, acMaxKw: Int) = EvProfile(
            massKg = massKg,
            roadLoadA = massKg * GRAVITY * ROLLING,
            roadLoadB = LINEAR,
            roadLoadC = 0.5f * EnergyModel.AIR_DENSITY * dragAreaM2,
            dcPeakW = dcPeakKw * 1000,
            acMaxW = acMaxKw * 1000,
        )
    }
}

/**
 * The car model the driver picked, for the energy model and the battery size (BYD sells most models
 * with two packs, and the body, not the pack, sets the drag). Per entry: usable pack (kWh), EU unladen
 * mass with driver (kg), drag area Cd·A (m²), DC peak (kW), on-board charger (kW).
 *
 * Sources (facts only, cross-checked 2026-11-30): byd-trip-stats `CarConfig.kt` (pack, mass, Cd·A,
 * angoikon/byd-trip-stats), EV-database.org and BYD's regional spec sheets (pack, DC, AC). Battery-electric
 * export models only; PHEVs (DM-i) and China-only trims are left out. Cd·A is published Cd × an
 * estimated frontal area, so it is an estimate everywhere. Where sources disagree on the DC peak, the
 * lower value is used (Maps then plans a longer stop, not a missed one).
 * [AUTOMATIC] learns the pack from the car ([EvCapacity]) and uses a conservative SUV body.
 */
enum class EvCarModel(val label: String, val capacityKwh: Double?, val profile: EvProfile?) {
    AUTOMATIC("Automatic", null, null),
    ATTO1_30("Atto 1 / Dolphin Surf 30.1 kWh", 30.08, EvProfile.of(1294, 0.653f, 65, 11)),
    ATTO1_39("Atto 1 38.9 kWh", 38.88, EvProfile.of(1280, 0.653f, 40, 7)),
    DOLPHIN_SURF_43("Dolphin Surf 43.2 kWh", 43.2, EvProfile.of(1390, 0.653f, 65, 11)),
    DOLPHIN_45("Dolphin 44.9 kWh", 44.9, EvProfile.of(1650, 0.682f, 60, 7)),
    DOLPHIN_60("Dolphin 60.4 kWh", 60.4, EvProfile.of(1733, 0.682f, 88, 11)),
    ATTO2_45("Atto 2 45.1 kWh", 45.1, EvProfile.of(1570, 0.700f, 65, 11)),
    ATTO2_51("Atto 2 51.1 kWh", 51.1, EvProfile.of(1610, 0.700f, 65, 11)),
    ATTO2_65("Atto 2 64.8 kWh", 64.8, EvProfile.of(1720, 0.700f, 82, 11)),
    ATTO3_50("Atto 3 49.9 kWh", 49.92, EvProfile.of(1760, 0.694f, 70, 7)),
    ATTO3_60("Atto 3 60.5 kWh", 60.48, EvProfile.of(1825, 0.694f, 88, 11)),
    ATTO3_EVO_RWD("Atto 3 Evo 74.9 kWh RWD", 74.88, EvProfile.of(1880, 0.694f, 220, 11)),
    ATTO3_EVO_AWD("Atto 3 Evo 74.9 kWh AWD", 74.88, EvProfile.of(1990, 0.694f, 220, 11)),
    SEAL_61("Seal 61.4 kWh RWD", 61.4, EvProfile.of(2045, 0.568f, 110, 11)),
    SEAL_82("Seal 82.5 kWh RWD", 82.5, EvProfile.of(2130, 0.568f, 150, 11)),
    SEAL_82_AWD("Seal 82.5 kWh AWD", 82.5, EvProfile.of(2260, 0.568f, 150, 11)),
    SEAL_U_72("Seal U 71.8 kWh", 71.8, EvProfile.of(2095, 0.762f, 115, 11)),
    SEAL_U_87("Seal U 87.0 kWh", 87.0, EvProfile.of(2222, 0.762f, 140, 11)),
    SEALION7_72("Sealion 7 71.8 kWh RWD", 71.8, EvProfile.of(2160, 0.78f, 150, 11)),
    SEALION7_82("Sealion 7 82.5 kWh RWD", 82.5, EvProfile.of(2311, 0.78f, 150, 11)),
    SEALION7_82_AWD("Sealion 7 82.5 kWh AWD", 82.5, EvProfile.of(2380, 0.78f, 150, 11)),
    SEALION7_91("Sealion 7 91.3 kWh AWD", 91.3, EvProfile.of(2435, 0.78f, 230, 11)),
    EMAX7_55("eMAX 7 / M6 55.4 kWh", 55.4, EvProfile.of(1870, 0.868f, 89, 7)),
    EMAX7_72("eMAX 7 / M6 71.8 kWh", 71.8, EvProfile.of(1925, 0.868f, 115, 7)),
    HAN_85("Han EV 85.4 kWh RWD", 85.44, EvProfile.of(2165, 0.601f, 120, 11)),
    HAN_85_AWD("Han EV 85.4 kWh AWD", 85.44, EvProfile.of(2335, 0.601f, 120, 11)),
    TANG_86("Tang EV 86.4 kWh", 86.4, EvProfile.of(2530, 0.827f, 110, 7)),
    TANG_109("Tang EV 108.8 kWh", 108.8, EvProfile.of(2635, 0.827f, 170, 11)),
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

    /**
     * The capacity to announce: the chosen model's pack, worn by the car's state of health [sohPercent]
     * when it reports one, else the learned one (already the worn pack: it comes from the remaining
     * energy), else none.
     */
    fun forModel(model: EvCarModel, learned: Long?, sohPercent: Int? = null): Long? =
        model.capacityWh?.let { new -> sohPercent?.takeIf { it in MIN_SOH..100 }?.let { new * it / 100 } ?: new }
            ?: learned?.takeIf { it in MIN_WH..MAX_WH }

    /** A state of health under this is not a real pack's (Kom-BYDMate's sanity floor). */
    const val MIN_SOH = 50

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
