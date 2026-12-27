package com.carlink.core.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import com.andrerinas.openheadunit.HostIntegration
import com.carlink.core.diagnostics.EventLog

/**
 * Changan / Oshan units on Coagent (ChinaTSP) Android 9 Automotive firmware (issue #99, reporter's logcat).
 * Its framework swallows the wheel keys and re-sends them as the implicit broadcast
 * `com.coagent.intent.action.KEY_CHANGED` (extras `Key_code` String, `Key_state` "DOWN"/"UP"), and
 * writes the headlights to `Settings.System show_mode` (1 day, 0 night). Detected by the firmware's
 * voice app `com.chinatsp.ifly`; nowhere else are the broadcast or the key read.
 */
internal object CoagentUnit {
    const val KEY_ACTION = "com.coagent.intent.action.KEY_CHANGED"
    const val LIGHTS_KEY = "show_mode"
    private const val DAY = 1
    private val MARKER_PACKAGES = listOf("com.chinatsp.ifly")

    fun present(context: Context): Boolean = MARKER_PACKAGES.any {
        runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess
    }

    /**
     * Key codes are DiAuto's (standard Android): PRE and NEXT are the media keys, VR the voice key.
     * VOLUP, VOLDOWN and MUTE are left to the stereo (volume is never learnable), like any other
     * code: null.
     */
    fun keyCode(code: String?): Int? = when (code?.trim()?.uppercase()) {
        "PRE" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        "NEXT" -> KeyEvent.KEYCODE_MEDIA_NEXT
        "VR" -> KeyEvent.KEYCODE_VOICE_ASSIST
        else -> null
    }

    /** A KEY_CHANGED broadcast as (key code, press); null for a key CarLink does not use or an unknown state. */
    fun parse(code: String?, state: String?): Pair<Int, Boolean>? {
        val key = keyCode(code) ?: return null
        return when (state?.trim()?.uppercase()) {
            "DOWN" -> key to true
            "UP" -> key to false
            else -> null
        }
    }

    /** `show_mode` as night (0) or day (1); null for a missing or other value. */
    fun nightFromShowMode(value: String?): Boolean? = when (value?.trim()?.toIntOrNull()) {
        0 -> true
        DAY -> false
        else -> null
    }

    fun lightsNight(context: Context): Boolean? = if (!present(context)) null
    else nightFromShowMode(runCatching { Settings.System.getString(context.contentResolver, LIGHTS_KEY) }.getOrNull())

    private val seenUnknown = HashSet<String>()

    /** Both processes: on a Coagent unit only, the wheel broadcast and DiAuto's headlight key. */
    fun install(context: Context) {
        val app = context.applicationContext
        if (!present(app)) return
        HostIntegration.extraKeyActions = listOf(KEY_ACTION)
        HostIntegration.extraKey = { intent -> fromIntent(intent) }
        HostIntegration.carSignalKey = LIGHTS_KEY
        HostIntegration.carSignalDayValue = DAY
    }

    /**
     * Asked for each Next and Previous broadcast: true when CarLink is registered with the car's FCE key
     * service, which brings them too (connection/FceWheelKeys), so one press never reaches Android Auto twice. Set in `:aa`.
     */
    @Volatile var mediaKeysHandledElsewhere: () -> Boolean = { false }

    private fun fromIntent(intent: Intent): Pair<Int, Boolean>? {
        val code = intent.getStringExtra("Key_code")
        val state = intent.getStringExtra("Key_state")
        val key = parse(code, state)
        // Keys and states nothing maps are logged once, for the diagnostics report.
        if (key == null && seenUnknown.add("$code/$state")) EventLog.add("CarLink", "Coagent KEY_CHANGED not used: Key_code=$code Key_state=$state")
        val media = key?.first == KeyEvent.KEYCODE_MEDIA_NEXT || key?.first == KeyEvent.KEYCODE_MEDIA_PREVIOUS
        return if (media && mediaKeysHandledElsewhere()) null else key
    }
}
