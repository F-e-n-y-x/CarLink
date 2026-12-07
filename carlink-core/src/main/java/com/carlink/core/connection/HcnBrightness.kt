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
 * Used only where both levels exist and differ, and no other source applies.
 */
internal object HcnBrightness {
    const val KEY = "screen_brightness"
    const val DAY_KEY = "day_screen_brightness"
    const val NIGHT_KEY = "night_screen_brightness"

    private fun int(context: Context, key: String): Int? =
        runCatching { Settings.System.getString(context.contentResolver, key) }.getOrNull()?.trim()?.toIntOrNull()

    /** Both levels exist and differ, and no firmware-specific or SETTING_SCREEN_ILL signal applies. */
    fun present(context: Context): Boolean {
        val day = int(context, DAY_KEY) ?: return false
        val night = int(context, NIGHT_KEY) ?: return false
        return day != night && !HeadUnitSignals.isStereo(context) && !CoagentUnit.present(context) && !ScreenIll.present(context)
    }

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

    fun lightsNight(context: Context): Boolean? = if (present(context)) read(context) else null

    /** Both processes: Android Auto's car-signal mode follows screen_brightness and asks [read]. */
    fun install(context: Context) {
        val app = context.applicationContext
        if (!present(app)) return
        HostIntegration.carSignalKey = KEY
        HostIntegration.carSignalNight = { read(it) }
    }
}
