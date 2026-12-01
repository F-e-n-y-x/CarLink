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

    /** The car's last battery reading, for Home's status strip; null until one arrives. */
    val battery = kotlinx.coroutines.flow.MutableStateFlow<com.carlink.core.status.BatteryReading?>(null)

    /** Installs the hooks; idempotent. */
    fun install(clock: () -> Long = SystemClock::elapsedRealtime) {
        com.shilapi.xcertplay.hud.BydNavigationOutputs.onBatteryPercent = { percent, charging ->
            battery.value = com.carlink.core.status.BatteryStatus.car(percent, charging)
        }
        com.shilapi.xcertplay.hud.BydNavigationOutputs.onBatteryRead = { shell -> onBatteryRead(shell, clock()) }
    }

    /** Outside °C on every reading; SOH and the rated capacity once (a few tries), they hardly change. */
    internal fun onBatteryRead(shell: (String) -> String?, at: Long) {
        val ids = order ?: Ids.order(Ids.of(shell)).also { order = it }
        val outside = outsideC(shell, ids)
        if (soh == null && tries < SOH_TRIES) {
            tries++
            soh = sohPercent(shell, ids)
            Log.i(TAG, "state of health ${soh ?: "unread"} %, rated capacity ${ratedAh(shell, ids) ?: "unread"}, outside ${outside ?: "unread"} °C (${ids.first()} first)")
        }
        latest = Values(outside, soh, at)
    }

    internal fun reset() {
        battery.value = null
        latest = null
        soh = null
        tries = 0
        order = null
    }

    /** The detected protocol's addresses first, then the other's: an unknown or odd head unit still reads. */
    @Volatile private var order: List<Ids>? = null

    /**
     * The SDK's addresses by bus protocol (BYDAutoFeatureIds sets them from isCanFD): the A/C outside
     * temperature (getTemprature(4), AC_TEMP_OUT), the instrument one (getOutCarTemperature,
     * INSTRUMENT_DD_OUT_TEMP), STATISTIC_BATTERY_HEALTHY_INDEX and BODYWORK_BATTERY_CAPACITY. The
     * instrument reads -10011 on a DiLink 3 Tang (CAN) and 0 on DiLink 5, so the A/C sensor backs it.
     */
    internal enum class Ids(val acOut: Int, val instrumentOut: Int, val soh: Int, val capacity: Int) {
        CANFD(0x40400038, 0x4A503040, 0x44400028, 0x44500010),
        CAN(0x13B00038, 0x408, 0x44400828, 0x44500810);

        companion object {
            /** As DiPlay's BydBattery.protocol: ro.car.protocol, else sys.car.protocol (Tang, DiLink 5). */
            fun of(shell: (String) -> String?): Ids? {
                val value = shell("getprop ro.car.protocol")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: shell("getprop sys.car.protocol")?.trim()
                return when (value?.uppercase()) { "CANFD" -> CANFD; "CAN" -> CAN; else -> null }
            }

            fun order(detected: Ids?): List<Ids> = detected?.let { listOf(it) + (entries - it) } ?: listOf(CANFD, CAN)
        }
    }

    /**
     * Outside °C (whole °C): per protocol in [ids] order, the instrument, then the A/C sensor. A 0 is
     * kept only when nothing else answers (DiLink 5's instrument reads 0).
     */
    internal fun outsideC(shell: (String) -> String?, ids: List<Ids>): Int? {
        var zero: Int? = null
        for (set in ids) {
            for (read in listOf("1007 i32 ${set.instrumentOut}", "1000 i32 ${set.acOut}")) {
                val c = int(shell("service call autoservice 5 i32 $read"))?.takeIf { it in -40..60 } ?: continue
                if (c != 0) return c
                zero = 0
            }
        }
        return zero
    }

    /** State of health in whole %; under 50 is not a real pack (Kom-BYDMate's floor), PHEVs read nonsense. */
    internal fun sohPercent(shell: (String) -> String?, ids: List<Ids>): Int? = ids.firstNotNullOfOrNull { set ->
        int(shell("service call autoservice 5 i32 1014 i32 ${set.soh}"))?.takeIf { it in 50..100 }
    }

    /** BYDAutoBodyworkDevice.getBatteryCapacity: units unclear (118 on a Tang 86.4), so logged only. */
    internal fun ratedAh(shell: (String) -> String?, ids: List<Ids>): Int? = ids.firstNotNullOfOrNull { set ->
        int(shell("service call autoservice 5 i32 1001 i32 ${set.capacity}"))?.takeIf { it in 1..60000 && it !in setOf(254, 255) }
    }

    /** The signed int after a zero exception code in a `service call` reply. */
    internal fun int(reply: String?): Int? {
        val words = reply?.substringAfter("Parcel(", "")?.substringBefore('\'')?.trim()?.split(Regex("\\s+"))
            ?.mapNotNull { w -> w.takeIf { it.length == 8 }?.toLongOrNull(16) } ?: return null
        if (words.size < 2 || words[0] != 0L) return null
        return words[1].toInt()
    }
}
