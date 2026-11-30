package com.carlink.core.connection.aa

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.carlink.core.ev.EvCapacity
import com.carlink.core.ev.EvCarModel
import com.carlink.core.ev.EvReading
import com.carlink.core.settings.UnifiedSettings
import com.carlink.core.settings.VehicleProfile

/**
 * Main process: the car's battery for an Android Auto session (issue #115,
 * design/EV_ROUTING_ANDROID_AUTO.md). [startExtras] tells ":aa" whether to announce an EV (a known
 * pack, not a live reading, so a slow ADB read never decides the session); [start] then reads
 * DiPlay's BYD battery cache every [POLL_MILLIS] and hands each new reading to [send] as a
 * [AaProtocol.COMMAND_BATTERY]. [stop] comes before the session's stop command: a battery broadcast
 * after it would start ":aa" again with no engine.
 */
internal class EvBatteryFeed(
    context: Context,
    private val settings: () -> UnifiedSettings,
    private val vehicleProfile: () -> VehicleProfile,
    /** One reading, or null while none is at hand. Starts the car's reader on first use. */
    private val read: () -> EvReading? = defaultReader(context.applicationContext),
    private val lowPercent: () -> Int = { com.shilapi.xcertplay.hud.BydOutputSettings.lowChargePercent(context.applicationContext) },
    private val handler: Handler = Handler(Looper.getMainLooper()),
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var send: ((Intent.() -> Unit) -> Unit)? = null

    /** The switch is on and the car is a BYD: only then is the car's reader ever started. */
    private fun enabled(): Boolean =
        debugReading != null || (settings().shareBattery && vehicleProfile() == VehicleProfile.BYD_DILINK)

    /** What this session announces, or null (switch off, not BYD, or no pack known yet). */
    fun capability(): AaVehicleEnergy.Capability? {
        val s = settings()
        if (!enabled()) return null
        val capacity = EvCapacity.forModel(s.evModel, learnedCapacityWh(), savedSoh()) ?: run {
            Log.i(TAG, "battery shared, but the pack size is not known yet: learning it this session (or choose the car model)")
            return null
        }
        return AaVehicleEnergy.Capability(capacity, s.evModel, s.chargingPlugs.androidAuto, lowPercent())
    }

    /** Extras for every start command (USB, wireless, Self Mode). Also starts the car's reader. */
    fun startExtras(): Intent.() -> Unit {
        val ev = capability()
        val now = if (enabled()) readAndLearn() else null
        return {
            if (ev != null) {
                putExtra(AaProtocol.EXTRA_EV_CAPACITY_WH, ev.capacityWh)
                putExtra(AaProtocol.EXTRA_EV_MODEL, ev.model.name)
                putExtra(AaProtocol.EXTRA_EV_PLUGS, ev.plugs)
                putExtra(AaProtocol.EXTRA_EV_LOW_PERCENT, ev.lowPercent)
                now?.let { putReading(it) }
            }
        }
    }

    /** Polls while the session runs; [send] posts one command to ":aa". Main thread. */
    fun start(send: (Intent.() -> Unit) -> Unit) {
        stop()
        if (!enabled()) return
        this.send = send
        handler.post(poll)
    }

    fun stop() {
        handler.removeCallbacks(poll)
        send = null
    }

    private val poll = object : Runnable {
        override fun run() {
            val to = send ?: return
            val now = readAndLearn()
            // Every poll, even unchanged: ":aa" sends only changes, but needs a fresh reading to keep sending.
            if (now != null) to { putReading(now) }
            handler.postDelayed(this, POLL_MILLIS)
        }
    }

    private fun readAndLearn(): EvReading? {
        val now = debugReading?.copy(takenAtMillis = SystemClock.elapsedRealtime()) ?: runCatching(read).getOrNull() ?: return null
        val learned = learnedCapacityWh()
        EvCapacity.learn(learned, now)?.takeIf { it != learned }?.let { prefs.edit().putLong(KEY_LEARNED_WH, it).apply() }
        // Kept for the next start: the capacity is decided before this session's first reading.
        now.sohPercent?.takeIf { it != savedSoh() }?.let { prefs.edit().putInt(KEY_SOH, it).apply() }
        return now
    }

    private fun learnedCapacityWh(): Long? = prefs.getLong(KEY_LEARNED_WH, 0L).takeIf { it > 0 }

    private fun savedSoh(): Int? = prefs.getInt(KEY_SOH, 0).takeIf { it >= EvCapacity.MIN_SOH }

    private fun Intent.putReading(r: EvReading) {
        putExtra(AaProtocol.EXTRA_BATTERY_PERCENT, r.percent)
        putExtra(AaProtocol.EXTRA_BATTERY_RANGE_KM, r.rangeKm)
        putExtra(AaProtocol.EXTRA_BATTERY_CHARGING, r.charging)
        putExtra(AaProtocol.EXTRA_BATTERY_TAKEN_AT, r.takenAtMillis)
        r.outsideC?.let { putExtra(AaProtocol.EXTRA_OUTSIDE_C, it) }
    }

    companion object {
        private const val TAG = "CarLink-EV"
        const val POLL_MILLIS = 10_000L
        private const val PREFS = "carlink_ev"
        private const val KEY_LEARNED_WH = "learned_capacity_wh"
        private const val KEY_SOH = "soh_percent"

        private val debugReading: EvReading? get() = com.carlink.core.ev.EvDebugReading.reading

        /** The pack learned from the car so far (settings line), or null. */
        fun learnedCapacityWh(context: Context): Long? =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LEARNED_WH, 0L).takeIf { it > 0 }

        private fun defaultReader(app: Context): () -> EvReading? {
            var provider: com.shilapi.xcertplay.transport.VehicleStatusProvider? = null
            var startedAt = 0L
            return {
                // batteryStatus() (re)starts the reader; DiPlay closes ADB after 2 idle minutes.
                val now = SystemClock.elapsedRealtime()
                if (provider == null || now - startedAt > 60_000L) {
                    com.carlink.core.ev.BydCarData.install()
                    provider = com.shilapi.xcertplay.hud.BydNavigationOutputs.batteryStatus(app)
                    startedAt = now
                }
                provider?.snapshot()?.let {
                    // Stamped with the time DiPlay read the car (the hook runs right after), not this poll.
                    val car = com.carlink.core.ev.BydCarData.latest
                    EvReading(it.batteryPercent, it.currentChargeWh, it.rangeKm, it.charging, car?.readAtMillis ?: now, car?.outsideC, car?.sohPercent)
                }
            }
        }
    }
}

/** For the settings screen: the car model's pack, or the learned one, in kWh text; null when neither. */
fun evCapacityText(context: Context, model: EvCarModel): String? =
    EvCapacity.forModel(model, EvBatteryFeed.learnedCapacityWh(context))?.let(EvCapacity::kwh)
