package com.carlink.core.connection

import android.content.Context
import android.provider.Settings
import com.andrerinas.openheadunit.HostIntegration
import com.carlink.core.settings.CoagentUnit

/**
 * HCN head units (MT8163 "alps tb8163p3_bsp", com.hcn.* system apps) publish no headlight key, but
 * switch `Settings.System screen_brightness` between their `day_screen_brightness` and
 * `night_screen_brightness` levels when the headlights go on and off (2026-12-06, a 07-13 Equinox on
 * a SimpleSoft CAN box: 255 and 10, within a second of the switch, three times out of three).
 *
 * Kept off every other unit: it needs the HCN firmware (one of [MARKER_PACKAGES]), both levels
 * present and different, and no FYT/Joying, Coagent or SETTING_SCREEN_ILL signal. And it is trusted
 * only once the screen has been seen at the night level on this unit ([NIGHT_SEEN]): an HCN stereo
 * whose headlight wire is not connected never goes there, and keeps Automatic's sunrise/sunset.
 */
internal object HcnBrightness {
    const val KEY = "screen_brightness"
    const val DAY_KEY = "day_screen_brightness"
    const val NIGHT_KEY = "night_screen_brightness"
    private val MARKER_PACKAGES = listOf("com.hcn.autosetting", "com.hcn.autocan")
    private const val PREFS = "carlink_hcn_lights"
    private const val NIGHT_SEEN = "night_level_seen"

    private fun int(context: Context, key: String): Int? =
        runCatching { Settings.System.getString(context.contentResolver, key) }.getOrNull()?.trim()?.toIntOrNull()

    private fun hcnFirmware(context: Context): Boolean = MARKER_PACKAGES.any {
        runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess
    }

    /** An HCN unit with two different levels and no firmware-specific or SETTING_SCREEN_ILL signal. */
    fun eligible(context: Context): Boolean {
        val day = int(context, DAY_KEY) ?: return false
        val night = int(context, NIGHT_KEY) ?: return false
        return day != night && hcnFirmware(context) && !HeadUnitSignals.isStereo(context) &&
            !CoagentUnit.present(context) && !ScreenIll.present(context)
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The screen has been at the night level on this unit at least once: its headlight wire works. */
    fun nightSeen(context: Context): Boolean = prefs(context).getBoolean(NIGHT_SEEN, false)

    /**
     * Night when the screen is at the night level, day at the day level. A level the driver moved by
     * hand counts as whichever of the two it is nearer, so it never reads as "no signal".
     */
    fun nightFrom(current: Int?, day: Int?, night: Int?): Boolean? {
        if (current == null || day == null || night == null || day == night) return null
        return Math.abs(current - night) < Math.abs(current - day)
    }

    private fun read(context: Context): Boolean? =
        nightFrom(int(context, KEY), int(context, DAY_KEY), int(context, NIGHT_KEY))

    /**
     * The lights, or null off HCN units and until the night level has been seen. Seeing the screen at
     * exactly the night level marks the unit as wired (a hand-moved level does not).
     */
    fun lightsNight(context: Context): Boolean? {
        if (!eligible(context)) return null
        val now = int(context, KEY)
        if (!nightSeen(context)) {
            if (now == null || now != int(context, NIGHT_KEY)) return null
            prefs(context).edit().putBoolean(NIGHT_SEEN, true).apply()
        }
        return read(context)
    }

    /**
     * Both processes, on an HCN unit: Android Auto's car-signal mode follows screen_brightness and asks
     * [read]. It only runs that mode when the main process found a signal ([lightsNight] non-null).
     */
    fun install(context: Context) {
        val app = context.applicationContext
        if (!eligible(app)) return
        HostIntegration.carSignalKey = KEY
        HostIntegration.carSignalNight = { read(it) }
    }
}
