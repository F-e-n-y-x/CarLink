package com.carlink.core.ev

import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * The vehicle energy model Android Auto passes to Google Maps (`SensorBatch` field 23).
 *
 * Maps reads only the current energy (1.3) and capacity (1.4) on the phone; Google's servers make
 * the arrival and charge-time prediction from the rest, so the model carries the full set that the
 * working implementations send (Ford's, Open-HMG's): road load, drivetrain and battery losses,
 * auxiliary drain and time-to-full tables. Field numbers follow Google's "Vehicle energy model
 * v1.2" as recovered from Maps by Open-HMG (design/EV_ROUTING_ANDROID_AUTO.md); the values are
 * computed here from an [EvProfile], nothing is copied.
 *
 * Fields Maps re-plans on when they move (road load, auxiliary drain) depend only on the profile, so
 * they stay put during a session; only the energy and capacity follow the car.
 */
object EnergyModel {
    const val AIR_DENSITY = 1.225f
    /** No outside temperature is read from the car yet: a mild default keeps the aux drain low. */
    const val DEFAULT_OUTSIDE_C = 15f

    // Drivetrain loss: spin (inverter, bearings) growing with speed, plus a share of the wheel power.
    private val SPEEDS_MPS = floatArrayOf(0f, 5f, 10f, 15f, 20f, 25f, 30f, 35f, 40f)
    private val WHEEL_POWERS_W = intArrayOf(0, 5_000, 10_000, 20_000, 35_000, 50_000, 75_000, 100_000, 150_000, 200_000)
    private const val MAX_BATTERY_POWER_W = 250_000
    private const val SPIN_W = 300f
    private const val SPIN_W_PER_MPS = 40f
    private const val DRIVETRAIN_SHARE = 0.06f

    // Battery loss I²R: loss = P² · R / V². 2e-7 per W sits between Ford's (≈0.03 Ω at 400 V) and
    // Open-HMG's (0.1 Ω at 650 V) packs: 2 kW lost at 100 kW.
    private const val BATTERY_LOSS_PER_W = 2.0e-7

    /** Climate and electronics while driving, by outside temperature (°C → W). */
    private val AUX_DRAIN = listOf(
        -30f to 7_000, -20f to 5_000, -10f to 3_500, 0f to 2_000, 5f to 1_200, 10f to 600,
        18f to 400, 24f to 400, 30f to 600, 35f to 750, 40f to 900,
    )

    /**
     * Share of the DC peak the pack takes by state of charge: a generic LFP (BYD Blade) curve that
     * holds the peak through the middle and tapers above 80 %.
     */
    private val DC_CURVE = listOf(
        0.00 to 0.75, 0.10 to 1.00, 0.55 to 1.00, 0.80 to 0.75, 0.85 to 0.45, 0.90 to 0.32, 0.95 to 0.22, 1.00 to 0.10,
    )
    private val CHARGERS_W = intArrayOf(350_000, 250_000, 150_000, 100_000, 50_000, 25_000, 22_000, 11_000, 7_400, 3_700)
    private const val AC_CHARGER_MAX_W = 22_000
    private const val DC_EFFICIENCY = 0.95
    private const val AC_EFFICIENCY = 0.90
    /** Table grid: 0.5 % of the pack, each cell integrated in four slices. */
    private const val CELLS = 200
    private const val SLICES = 4
    /** Points of each time-to-full row, in cells of headroom: every 5 % to 10 %, every 1 % below, then 0.5 %. */
    private val HEADROOM_CELLS = (200 downTo 20 step 10) + (18 downTo 2 step 2) + 1

    /**
     * The model's bytes (the message itself; DiAuto puts it in `SensorBatch.vehicle_energy_model`).
     * The energy is [percent] of [capacityWh] ([EvReading.energyWh]), so Maps' battery % equals the dash.
     */
    fun encode(percent: Double, capacityWh: Long, profile: EvProfile, outsideC: Float = DEFAULT_OUTSIDE_C): ByteArray {
        require(capacityWh in EvCapacity.MIN_WH..EvCapacity.MAX_WH) { "capacity $capacityWh Wh" }
        val energy = EvReading(percent, null, 0, false, 0).energyWh(capacityWh)
        return ProtoWriter().apply {
            message(1) { // vehicle info
                message(2) { int32(1, profile.massKg) }
                message(3) { int32(1, energy.toInt()) }
                message(4) { int32(1, capacityWh.toInt()) }
                float(6, AIR_DENSITY)
                float(7, outsideC)
                uint32(10, profile.dcPeakW.toLong())
            }
            message(2) { // road load
                message(1) { float(1, profile.roadLoadA) }
                message(2) { float(1, profile.roadLoadB) }
                message(3) { float(1, profile.roadLoadC) }
            }
            message(3) { // drivetrain loss by speed: wheel power → loss
                for (speed in SPEEDS_MPS) message(7) {
                    float(1, speed)
                    for (power in WHEEL_POWERS_W) {
                        message(2) { sint32(1, power); message(2) { int32(1, drivetrainLossW(speed, power)) } }
                    }
                }
            }
            message(4) { // DC charge power by energy, on the pack's axis (as Ford's and Open-HMG's models)
                for ((fraction, share) in DC_CURVE) {
                    message(1) { int32(1, (capacityWh * fraction).roundToInt()); uint32(2, (profile.dcPeakW * share).roundToLong()) }
                }
            }
            message(5) { // battery loss: battery power → loss
                for (power in 0..MAX_BATTERY_POWER_W step 25_000) {
                    message(4) { sint32(1, power); message(2) { int32(1, batteryLossW(power)) } }
                }
            }
            for ((temp, watts) in AUX_DRAIN) message(7) { float(1, temp); message(4) { int32(1, watts) } }
            message(8) { // time to full by charger power
                for (charger in CHARGERS_W) message(1) {
                    int32(1, charger)
                    for ((headroom, seconds) in chargeTable(capacityWh, charger, profile)) {
                        message(2) { int32(1, headroom); int32(2, seconds) }
                    }
                }
            }
        }.toByteArray()
    }

    internal fun drivetrainLossW(speedMps: Float, wheelPowerW: Int): Int =
        (SPIN_W + SPIN_W_PER_MPS * speedMps + DRIVETRAIN_SHARE * wheelPowerW).roundToInt()

    internal fun batteryLossW(powerW: Int): Int = (powerW.toDouble() * powerW * BATTERY_LOSS_PER_W).roundToInt()

    /** Charger-side power at [fraction] of the pack on a [chargerW] charger. */
    internal fun chargePowerW(fraction: Double, chargerW: Int, profile: EvProfile): Double =
        if (chargerW <= AC_CHARGER_MAX_W) minOf(chargerW, profile.acMaxW).toDouble()
        else minOf(chargerW.toDouble(), profile.dcPeakW * interpolate(DC_CURVE, fraction))

    /**
     * One time-to-full row: (Wh still needed to reach full, seconds to full from there), headroom
     * descending, no (0, 0) point: the layout of Ford's and Open-HMG's DC rows, which reproduced
     * Maps' displayed charge times.
     */
    internal fun chargeTable(capacityWh: Long, chargerW: Int, profile: EvProfile): List<Pair<Int, Int>> {
        val cell = capacityWh.toDouble() / CELLS
        val efficiency = if (chargerW <= AC_CHARGER_MAX_W) AC_EFFICIENCY else DC_EFFICIENCY
        // Seconds to charge cell i (from empty), summed from the top: toFull[i] = seconds from cell i to full.
        val toFull = DoubleArray(CELLS + 1)
        for (i in CELLS - 1 downTo 0) {
            var seconds = 0.0
            for (s in 0 until SLICES) {
                val fraction = (i + (s + 0.5) / SLICES) / CELLS
                seconds += 3600.0 * (cell / SLICES) / (chargePowerW(fraction, chargerW, profile) * efficiency)
            }
            toFull[i] = toFull[i + 1] + seconds
        }
        return HEADROOM_CELLS.map { cells -> (cells * cell).roundToInt() to toFull[CELLS - cells].roundToInt() }
    }

    private fun interpolate(points: List<Pair<Double, Double>>, x: Double): Double {
        if (x <= points.first().first) return points.first().second
        for ((a, b) in points.zipWithNext()) {
            if (x <= b.first) return a.second + (b.second - a.second) * (x - a.first) / (b.first - a.first)
        }
        return points.last().second
    }
}
