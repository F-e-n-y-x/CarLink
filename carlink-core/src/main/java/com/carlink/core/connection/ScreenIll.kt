package com.carlink.core.connection

import android.content.Context
import android.provider.Settings
import com.andrerinas.openheadunit.HostIntegration
import com.carlink.core.settings.CoagentUnit

/**
 * Head units whose launcher reads the headlight (illumination) state from `Settings.System
 * SETTING_SCREEN_ILL` (issue #125: the LiteDash launcher does; 1 = lights on). Used only where that
 * key exists and the firmware is not FYT/Joying or Coagent, which have their own. The key's meaning
 * is taken from the reporter's words, not from firmware or a log: 0 reads as day, anything else as night.
 */
internal object ScreenIll {
    const val KEY = "SETTING_SCREEN_ILL"

    private fun raw(context: Context): String? =
        runCatching { Settings.System.getString(context.contentResolver, KEY) }.getOrNull()

    /** The key exists, whatever the firmware. */
    fun keyExists(context: Context): Boolean = raw(context) != null

    /** The key exists and no firmware-specific signal applies. */
    fun present(context: Context): Boolean = keyExists(context) && !HeadUnitSignals.isStereo(context) && !CoagentUnit.present(context)

    fun nightFromValue(value: String?): Boolean? = value?.trim()?.toIntOrNull()?.let { it != 0 }

    fun lightsNight(context: Context): Boolean? = if (present(context)) nightFromValue(raw(context)) else null

    /** Both processes: Android Auto's car-signal mode reads this key (day is 0, DiAuto's default). */
    fun install(context: Context) {
        if (present(context.applicationContext)) HostIntegration.carSignalKey = KEY
    }
}
