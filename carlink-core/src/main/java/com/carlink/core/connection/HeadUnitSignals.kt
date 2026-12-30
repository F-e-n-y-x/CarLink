package com.carlink.core.connection

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.carlink.core.detect.HeadUnitDetector
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.settings.CoagentUnit
import com.carlink.core.settings.UnifiedSettingsStore
import com.shilapi.xcertplay.CarPlayHostIntegration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What an FYT or Joying stereo tells any app without root (re-headunit-apps/reports:
 * fyt-system-apps.md §5, joying-qcm6125.md §6), used only on those firmwares.
 *
 * Lights: both write the headlight (ILL) state to `Settings.System "car_mode"` (0 day, 1 night).
 * Under CarLink's Automatic day/night, CarPlay follows it through DiPlay's `stereoNight` hook and
 * Android Auto through DiAuto's own car-signal mode, which reads the same key
 * ([com.carlink.core.connection.aa.AaSessionSettings]). CarLink's own screens follow it through [night].
 *
 * Changan/Coagent units ([CoagentUnit], #99): the lights come from `show_mode` (1 day, 0 night) the same way.
 *
 * ACC on: Home's automatic start runs again ([Connection.onCarStarted]). Driver side: read once per
 * app start and kept as the driving-side default. Main process.
 */
object HeadUnitSignals {
    private const val CAR_MODE = "car_mode"

    private val lights = MutableStateFlow<Boolean?>(null)
    /**
     * The lights for CarLink's own theme: night (true), day, or null where Android's day/night decides.
     * The first value is there at once; a change must hold for [SETTLE_MILLIS], so a tunnel doesn't
     * flicker the screen. Kept here, not in a screen: Home is stopped while CarPlay shows.
     */
    val night: StateFlow<Boolean?> = lights.asStateFlow()
    private const val SETTLE_MILLIS = 2_000L
    private val main = Handler(Looper.getMainLooper())
    private var settling: Pair<Boolean?, Runnable>? = null

    private fun settle(value: Boolean?, atOnce: Boolean) {
        val waiting = settling
        // A firmware that writes the same value again must not restart the wait.
        if (!atOnce && waiting != null && waiting.first == value) return
        waiting?.let { main.removeCallbacks(it.second) }
        settling = null
        if (atOnce || value == lights.value) { lights.value = value; return }
        val apply = Runnable { settling = null; lights.value = value }
        settling = value to apply
        main.postDelayed(apply, SETTLE_MILLIS)
    }

    /**
     * The signal counts once the stereo has reported its lights both on and off (remembered across
     * starts). Until then Android's own mode decides, as without a signal: a key the firmware never
     * changes would otherwise hold CarLink light, or dark, for good.
     */
    private fun trusted(context: Context, night: Boolean?): Boolean? {
        val prefs = context.getSharedPreferences("carlink_head_unit_signals", Context.MODE_PRIVATE)
        val value = when (night) { true -> "lights_on_seen"; false -> "lights_off_seen"; null -> return null }
        if (!prefs.getBoolean(value, false)) prefs.edit().putBoolean(value, true).apply()
        return night.takeIf { prefs.getBoolean("lights_on_seen", false) && prefs.getBoolean("lights_off_seen", false) }
    }

    /** FYT or Joying firmware. */
    fun isStereo(context: Context): Boolean = HeadUnitDetector.isFyt || QzdHeadUnit.present(context)

    /** The stereo's lights as night (true) or day; null off FYT/Joying or where the key is missing. */
    fun lightsNight(context: Context): Boolean? = if (isStereo(context))
        nightFromCarMode(runCatching { Settings.System.getString(context.contentResolver, CAR_MODE) }.getOrNull())
    else CoagentUnit.lightsNight(context) ?: ScreenIll.lightsNight(context) // Changan/Coagent: show_mode (#99); else SETTING_SCREEN_ILL if present (#125)

    fun nightFromCarMode(value: String?): Boolean? = value?.trim()?.toIntOrNull()?.let { it != 0 }

    /** Starts following the stereo's signals for this process's life; nothing off FYT/Joying. */
    fun install(context: Context) {
        val app = context.applicationContext
        val coagent = CoagentUnit.present(app)
        if (!isStereo(app)) {
            // No ACC or driver-side signal is known for these units, only the lights.
            if (coagent) followLights(app, CoagentUnit.LIGHTS_KEY) else if (ScreenIll.present(app)) followLights(app, ScreenIll.KEY)
            return
        }
        followLights(app, CAR_MODE)
        followAcc(app)
        readDriverSide(app)
    }

    /**
     * ACC on as the car starting: FYT's `com.fyt.boot.ACCON` (com.syu.ms, fyt-system-apps.md §1) and
     * Joying's `com.zjinnova.zlink.action.POWER_ON` (CarService, MCU ACC). Both are implicit
     * broadcasts with no permission, so only a runtime receiver hears them; this one lives while the
     * main process does. A spoofed broadcast can cause what showing Home causes,
     * and at most once a minute a new try after a failure.
     */
    private fun followAcc(app: Context) {
        val filter = IntentFilter()
        if (HeadUnitDetector.isFyt) filter.addAction(FYT_ACC_ON)
        if (QzdHeadUnit.present(app)) filter.addAction(JOYING_ACC_ON)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                EventLog.add("CarLink", "stereo: ACC on (${intent.action})")
                if (intent.action == FYT_ACC_ON) FytZLinkBridge.onAccOn()
                Connection.onCarStarted(app)
            }
        }
        runCatching { ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED) }
    }

    /** The stereo's driver side becomes the driving-side default until the driver picks one (UnifiedSettingsStore). */
    private fun readDriverSide(app: Context) {
        val store = { right: Boolean ->
            EventLog.add("CarLink", "stereo: driver on the ${if (right) "right" else "left"}")
            UnifiedSettingsStore(app).saveStereoDriveSide(right)
        }
        if (HeadUnitDetector.isFyt) FytHeadUnit(app).readDriverSide(store)
        else QzdHeadUnit.createIfPresent(app)?.readDriverSide(store)
    }

    private const val FYT_ACC_ON = "com.fyt.boot.ACCON"
    private const val JOYING_ACC_ON = "com.zjinnova.zlink.action.POWER_ON"

    private fun followLights(app: Context, key: String) {
        fun read(atOnce: Boolean = false) {
            val night = lightsNight(app)
            if (night != CarPlayHostIntegration.stereoNight) {
                EventLog.add("CarLink", "stereo lights: ${night?.let { if (it) "night" else "day" } ?: "no signal"}")
            }
            CarPlayHostIntegration.stereoNight = night
            settle(trusted(app, night), atOnce)
        }
        read(atOnce = true)
        runCatching {
            app.contentResolver.registerContentObserver(Settings.System.getUriFor(key), false,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) = read()
                })
        }
    }
}
