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

/**
 * What an FYT or Joying stereo tells any app without root (re-headunit-apps/reports:
 * fyt-system-apps.md §5, joying-qcm6125.md §6), used only on those firmwares.
 *
 * Lights: both write the headlight (ILL) state to `Settings.System "car_mode"` (0 day, 1 night).
 * Under CarLink's Automatic day/night, CarPlay follows it through DiPlay's `stereoNight` hook and
 * Android Auto through DiAuto's own car-signal mode, which reads the same key
 * ([com.carlink.core.connection.aa.AaSessionSettings]).
 *
 * Changan/Coagent units ([CoagentUnit], #99): the lights come from `show_mode` (1 day, 0 night) the same way.
 * Units with `SETTING_SCREEN_ILL` ([ScreenIll], #125): from that key. HCN units ([HcnBrightness]): from
 * `screen_brightness` switching between the unit's day and night levels; Android Auto follows that key
 * through DiAuto's `carSignalNight` hook. Every other unit has no light signal and keeps sunrise/sunset.
 *
 * ACC on: Home's automatic start runs again ([Connection.onCarStarted]). Driver side: read once per
 * app start and kept as the driving-side default. Main process.
 */
internal object HeadUnitSignals {
    private const val CAR_MODE = "car_mode"

    /** FYT or Joying firmware. */
    fun isStereo(context: Context): Boolean = HeadUnitDetector.isFyt || QzdHeadUnit.present(context)

    /**
     * The stereo's lights as night (true) or day: FYT/Joying `car_mode`, else Coagent `show_mode`, else
     * `SETTING_SCREEN_ILL`, else an HCN unit's brightness levels. Null where none applies or the key is missing.
     */
    fun lightsNight(context: Context): Boolean? = if (isStereo(context))
        nightFromCarMode(runCatching { Settings.System.getString(context.contentResolver, CAR_MODE) }.getOrNull())
    else CoagentUnit.lightsNight(context) ?: ScreenIll.lightsNight(context) // Changan/Coagent: show_mode (#99); else SETTING_SCREEN_ILL if present (#125)
        ?: HcnBrightness.lightsNight(context) // else HCN units: screen_brightness at the day or night level

    fun nightFromCarMode(value: String?): Boolean? = value?.trim()?.toIntOrNull()?.let { it != 0 }

    /** Starts following the stereo's signals for this process's life: ACC and driver side on FYT/Joying, the lights on every unit above. */
    fun install(context: Context) {
        val app = context.applicationContext
        val coagent = CoagentUnit.present(app)
        if (!isStereo(app)) {
            // No ACC or driver-side signal is known for these units, only the lights.
            if (coagent) followLights(app, CoagentUnit.LIGHTS_KEY) else if (ScreenIll.present(app)) followLights(app, ScreenIll.KEY)
            // HCN: screen_brightness changes on every step of a slider drag, so ask only HcnBrightness
            // (install already ruled out the units above it in [lightsNight]).
            else if (HcnBrightness.eligible(app)) followLights(app, HcnBrightness.KEY) { HcnBrightness.lightsNight(it) }
            else HcnBrightness.equalLevel(app)?.let {
                EventLog.add("CarLink", "stereo lights: no signal: the stereo's day and night brightness levels are equal ($it), " +
                    "so the headlights change nothing; set them apart (headlights on, brightness one step lower) for Day and night to follow the lights")
            }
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
     * main process does. A spoofed broadcast can only cause what showing Home causes.
     */
    private fun followAcc(app: Context) {
        val filter = IntentFilter()
        if (HeadUnitDetector.isFyt) filter.addAction(FYT_ACC_ON)
        if (QzdHeadUnit.present(app)) filter.addAction(JOYING_ACC_ON)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                EventLog.add("CarLink", "stereo: ACC on (${intent.action})")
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

    private fun followLights(app: Context, key: String, lights: (Context) -> Boolean? = ::lightsNight) {
        fun read() {
            val night = lights(app)
            if (night != CarPlayHostIntegration.stereoNight) {
                EventLog.add("CarLink", "stereo lights: ${night?.let { if (it) "night" else "day" } ?: "no signal"}")
            }
            CarPlayHostIntegration.stereoNight = night
        }
        read()
        runCatching {
            app.contentResolver.registerContentObserver(Settings.System.getUriFor(key), false,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) = read()
                })
        }
    }
}
