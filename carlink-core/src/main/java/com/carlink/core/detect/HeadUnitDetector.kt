package com.carlink.core.detect

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.provider.Settings
import android.os.BatteryManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import java.util.Locale

/** Whether this device is a car display (head unit) rather than a phone or tablet. */
object HeadUnitDetector {
    /**
     * A car display when Android says so (car UI mode, Automotive), when the hardware is BYD's,
     * or when the device has neither a battery nor a phone radio: head units are powered by the
     * car, while phones and tablets (Wi-Fi tablets included) have a battery. Decides the wireless
     * path order (`WirelessPolicy`) and CarLink's car-sized layout.
     */
    fun looksLikeCarDisplay(context: Context, trustCarMode: Boolean = true): Boolean {
        ScreenType.forcedHandheld?.let { return !it } // the driver's Screen type
        val uiModeType = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        if (trustCarMode && uiModeType == Configuration.UI_MODE_TYPE_CAR) return true
        val pm = context.packageManager
        if (pm.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) return true
        val vendor = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase(Locale.ROOT)
        if ("byd" in vendor) return true
        return !pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) && !hasBattery(context)
    }

    /**
     * A phone or tablet whose screen turns: an accelerometer, auto-rotate on, a phone radio or a battery,
     * not Automotive and no [dashScreen]. Read at each session start: auto-rotate can change. Unlike
     * [looksLikeCarDisplay] it ignores the car UI mode, which a phone enters for a while (seen
     * 2026-11-10 on a Galaxy S25 while it was plugged in) and leaves again.
     */
    fun handheld(context: Context): Boolean {
        ScreenType.forcedHandheld?.let { return it } // the driver's Screen type
        val pm = context.packageManager
        if (pm.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) return false
        // Head units with a 4G modem or a reported battery passed the old test and lost their safe
        // area to the turning canvas (#65, #33). A screen that turns has a real accelerometer (the
        // feature XML is often copied from a tablet build) and auto-rotate on (car firmware pins it).
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        if (sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) == null) return false
        if (Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) != 1) return false
        // Some stereos have all of that and auto-rotate left on (MT8788, Android 9, 1920x720): their shape tells.
        if (dashScreen(context)) return false
        return pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) || hasBattery(context)
    }

    /** The built-in screen has the shape of a dashboard screen ([isDashShape]). */
    @Suppress("DEPRECATION") // getRealMetrics is the API-25-compatible way to read the panel.
    private fun dashScreen(context: Context): Boolean {
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return false
        val size = DisplayMetrics().also(display::getRealMetrics)
        return isDashShape(size.widthPixels, size.heightPixels, display.rotation)
    }

    /**
     * At least twice as wide as high the way it is built in (1920x720, 1280x480, 1600x720). Phones are as
     * long, but upright: [rotation] says how far the screen is turned from that. Tablets reach 16:9.
     */
    internal fun isDashShape(width: Int, height: Int, rotation: Int): Boolean {
        val turned = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        val (across, down) = if (turned) height to width else width to height
        return down > 0 && across >= 2 * down
    }

    /**
     * An FYT (Unisoc UIS7862/8581 "lsec") head unit. Its framework sends the iPhone's
     * USB_DEVICE_ATTACHED only to FYT's own com.syu.carlink (services.jar
     * UsbProfileGroupSettingsManager.deviceAttached), so CarLink has to look for iPhones itself.
     */
    val isFyt: Boolean by lazy { FYT_PROPERTIES.any { SystemProps.get(it) != null } }

    private val FYT_PROPERTIES = listOf("ro.lsec.platform", "ro.build.fytmanufacturer", "ro.fyt.uiid")

    internal fun hasBattery(context: Context): Boolean {
        val status = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return true
        return status.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)
    }
}
