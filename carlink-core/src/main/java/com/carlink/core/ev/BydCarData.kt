package com.carlink.core.ev

import android.os.SystemClock
import android.util.Log

/**
 * What CarLink reads from a BYD car next to DiPlay's battery reading (issue #115), through DiPlay's
 * one hook, `BydNavigationOutputs.onBatteryRead`: it runs on DiPlay's battery thread after each
 * battery reading, on the same local ADB shell. IDs, units and sources:
 * design/RESEARCH_2026-11_BYD_CAR_DATA.md.
 */
object BydCarData {
    private const val TAG = "CarLink-EV"
    private const val SOH_TRIES = 3

    data class Values(val outsideC: Int?, val sohPercent: Int?, val readAtMillis: Long)

    @Volatile var latest: Values? = null
        private set
    @Volatile private var soh: Int? = null
    @Volatile private var tries = 0

    /** Installs the hook; idempotent. */
    fun install(clock: () -> Long = SystemClock::elapsedRealtime) {
        com.shilapi.xcertplay.hud.BydNavigationOutputs.onBatteryRead = { shell -> onBatteryRead(shell, clock()) }
    }

    /** Outside °C on every reading; SOH and the rated capacity once (a few tries), they hardly change. */
    internal fun onBatteryRead(shell: (String) -> String?, at: Long) {
        if (soh == null && tries < SOH_TRIES) {
            tries++
            soh = sohPercent(shell)
            Log.i(TAG, "state of health ${soh ?: "unread"} %, rated capacity ${ratedAh(shell) ?: "unread"}")
        }
        latest = Values(outsideC(shell), soh, at)
    }

    internal fun reset() {
        latest = null
        soh = null
        tries = 0
    }

    /**
     * Outside °C, as BYDAutoInstrumentDevice.getOutCarTemperature (whole °C). DiLink 5 leaves that at
     * 0, so a 0 is checked against the A/C sensor (BYDAutoAcDevice.getTemprature(4)).
     */
    internal fun outsideC(shell: (String) -> String?): Int? {
        val instrument = int(shell("service call autoservice 5 i32 1007 i32 1246769216"))?.takeIf { it in -40..60 }
        if (instrument != null && instrument != 0) return instrument
        return int(shell("service call autoservice 5 i32 1000 i32 1077936184"))?.takeIf { it in -40..60 } ?: instrument
    }

    /**
     * State of health, STATISTIC_BATTERY_HEALTHY_INDEX in whole %; the id differs on the Song Plus
     * (DiLink 3). Under 50 is not a real pack (Kom-BYDMate's floor); PHEVs read nonsense.
     */
    internal fun sohPercent(shell: (String) -> String?): Int? =
        sequenceOf(1145045032, 1145047080).firstNotNullOfOrNull { id ->
            int(shell("service call autoservice 5 i32 1014 i32 $id"))?.takeIf { it in 50..100 }
        }

    /** BYDAutoBodyworkDevice.getBatteryCapacity: Ah on newer cars, 0.1 kWh on old ones, so logged only. */
    internal fun ratedAh(shell: (String) -> String?): Int? =
        int(shell("service call autoservice 5 i32 1001 i32 1146093584"))?.takeIf { it in 1..60000 && it !in setOf(254, 255) }

    /** The signed int after a zero exception code in a `service call` reply. */
    internal fun int(reply: String?): Int? {
        val words = reply?.substringAfter("Parcel(", "")?.substringBefore('\'')?.trim()?.split(Regex("\\s+"))
            ?.mapNotNull { w -> w.takeIf { it.length == 8 }?.toLongOrNull(16) } ?: return null
        if (words.size < 2 || words[0] != 0L) return null
        return words[1].toInt()
    }
}
