package com.carlink.core.connection.aa

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.andrerinas.openheadunit.HostIntegration
import com.carlink.core.ev.EnergyModel
import com.carlink.core.ev.EvCapacity
import com.carlink.core.ev.EvCarModel
import com.carlink.core.ev.EvReading
import com.carlink.core.ev.ProtoWriter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * ":aa" process: the car as an electric vehicle for Android Auto's EV routing (issue #115,
 * design/EV_ROUTING_ANDROID_AUTO.md).
 *
 * - Each start command says whether to announce an EV ([Capability]: a known pack, set in the main
 *   process); service discovery announces sensors 23 (energy model) and 6 (fuel) with it, without
 *   waiting for a reading.
 * - When the phone starts a sensor, the engine hands over a sender on that session's transport; the
 *   first value goes out at once if a reading is here, else with the first reading that arrives.
 * - Every reading is sent, and the last one again every [RESEND_MILLIS]; a send counts only when the
 *   transport took it. A reading older than [FRESH_MILLIS] is not sent (Maps keeps the last model).
 * - [clear] on the session's stop only, so an engine-internal reconnect keeps the EV.
 */
object AaVehicleEnergy : HostIntegration.VehicleEnergy {
    private const val TAG = "CarLink-EV"
    const val FRESH_MILLIS = 3 * 60_000L
    const val RESEND_MILLIS = 30_000L
    private const val FUEL_TYPE_ELECTRIC = 10
    /** Android Auto's SensorType numbers, and the matching `SensorBatch` fields. */
    internal const val SENSOR_ENERGY_MODEL = 23
    internal const val SENSOR_FUEL = 6
    private val SENSORS = intArrayOf(SENSOR_ENERGY_MODEL, SENSOR_FUEL)

    /** What this session announces. [plugs] are Android Auto wire numbers. */
    class Capability(val capacityWh: Long, val model: EvCarModel, val plugs: IntArray, val lowPercent: Int)

    @Volatile private var capability: Capability? = null
    @Volatile private var reading: EvReading? = null
    private val senders = HashMap<Int, (Int, ByteArray) -> Boolean>()
    private var resendStarted = false
    private val resend = Executors.newSingleThreadScheduledExecutor { Thread(it, "carlink-ev").apply { isDaemon = true } }

    /** From a start command's extras (main process: [AaProtocol.EXTRA_EV_CAPACITY_WH] …). */
    fun configure(intent: Intent) {
        val capacity = intent.getLongExtra(AaProtocol.EXTRA_EV_CAPACITY_WH, 0L)
        capability = if (capacity in EvCapacity.MIN_WH..EvCapacity.MAX_WH) Capability(
            capacity,
            EvCarModel.fromName(intent.getStringExtra(AaProtocol.EXTRA_EV_MODEL)),
            intent.getIntArrayExtra(AaProtocol.EXTRA_EV_PLUGS) ?: intArrayOf(),
            intent.getIntExtra(AaProtocol.EXTRA_EV_LOW_PERCENT, 20),
        ) else null
        readingFrom(intent)?.let { reading = it }
    }

    /** A [AaProtocol.COMMAND_BATTERY]: keep it and send it to a started sensor. */
    fun onReading(intent: Intent) {
        val next = readingFrom(intent) ?: return
        if (capability == null) return // no EV session: a late reading after the stop
        val before = reading
        reading = next
        // Unchanged readings only keep it fresh; the resend timer repeats the model.
        if (before == null || before.copy(takenAtMillis = 0) != next.copy(takenAtMillis = 0)) sendAll()
    }

    /** The session stopped. */
    @Synchronized
    fun clear() {
        capability = null
        reading = null
        senders.clear()
    }

    override fun discovery(): HostIntegration.EvDiscovery? {
        synchronized(this) { senders.clear() } // a new transport: the old senders are dead
        val ev = capability ?: return null
        Log.i(TAG, "announcing an EV: ${EvCapacity.kwh(ev.capacityWh)} kWh, ${ev.model.name}, plugs ${ev.plugs.toList()}, " +
            "reading ${if (reading != null) "ready" else "not yet"}")
        return HostIntegration.EvDiscovery(SENSORS, intArrayOf(FUEL_TYPE_ELECTRIC), ev.plugs)
    }

    override fun onSensorStarted(type: Int, send: (type: Int, sensorBatch: ByteArray) -> Boolean) {
        if (type !in SENSORS || capability == null) return
        synchronized(this) {
            senders[type] = send
            if (!resendStarted) {
                resendStarted = true
                resend.scheduleWithFixedDelay(::sendAll, RESEND_MILLIS, RESEND_MILLIS, TimeUnit.MILLISECONDS)
            }
        }
        Log.i(TAG, "the phone started sensor $type")
        send(type)
    }

    private fun sendAll() = runCatching { SENSORS.forEach(::send) }.onFailure { Log.w(TAG, "EV send failed: $it") }

    @Synchronized
    private fun send(type: Int) {
        val sender = senders[type] ?: return
        val ev = capability ?: return
        val now = reading?.takeIf { SystemClock.elapsedRealtime() - it.takenAtMillis <= FRESH_MILLIS } ?: return
        val batch = batch(type, ev, now)
        if (!sender(type, batch)) Log.d(TAG, "sensor $type not sent (transport gone or sensor not started)")
    }

    /** The encoded `SensorBatch` for [type] (internal for tests). */
    internal fun batch(type: Int, ev: Capability, now: EvReading): ByteArray = ProtoWriter().apply {
        if (type == SENSOR_ENERGY_MODEL) {
            bytes(SENSOR_ENERGY_MODEL, EnergyModel.encode(now.percent, ev.capacityWh, ev.model.profileFor(ev.capacityWh),
                now.outsideC?.toFloat() ?: EnergyModel.DEFAULT_OUTSIDE_C))
        } else message(SENSOR_FUEL) { // FuelData
            int32(1, now.percent.roundToInt().coerceIn(0, 100))
            int32(2, now.rangeKm.coerceAtLeast(0) * 1000) // metres
            bool(3, now.percent <= ev.lowPercent)
        }
    }.toByteArray()

    private fun readingFrom(intent: Intent): EvReading? {
        if (!intent.hasExtra(AaProtocol.EXTRA_BATTERY_PERCENT)) return null
        val percent = intent.getDoubleExtra(AaProtocol.EXTRA_BATTERY_PERCENT, -1.0).takeIf { it in 0.0..100.0 } ?: return null
        return EvReading(
            percent = percent,
            remainingWh = null,
            rangeKm = intent.getIntExtra(AaProtocol.EXTRA_BATTERY_RANGE_KM, 0),
            charging = intent.getBooleanExtra(AaProtocol.EXTRA_BATTERY_CHARGING, false),
            takenAtMillis = intent.getLongExtra(AaProtocol.EXTRA_BATTERY_TAKEN_AT, SystemClock.elapsedRealtime()),
            outsideC = if (intent.hasExtra(AaProtocol.EXTRA_OUTSIDE_C)) intent.getIntExtra(AaProtocol.EXTRA_OUTSIDE_C, 0) else null,
        )
    }
}
