package com.carlink.core.settings

import android.content.Context

/**
 * How and when phones connect. Engine settings stay in each engine; a host's own screen
 * preferences (CarLink's are `ui.UiPreferences`) live in the host.
 */
class CarLinkPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Start the right engine when a phone is plugged in. */
    var autoConnectUsb: Boolean
        get() = prefs.getBoolean(KEY_AUTO_USB, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_USB, value).apply()

    /** Start wireless projection when a paired phone's Bluetooth connects to the car. */
    var autoConnectBluetooth: Boolean
        get() = prefs.getBoolean(KEY_AUTO_BLUETOOTH, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_BLUETOOTH, value).apply()

    /** Turn this screen's Bluetooth on as the stereo wakes or CarLink opens (connection/BluetoothPower, #255). */
    var turnBluetoothOn: Boolean
        get() = prefs.getBoolean(KEY_TURN_BLUETOOTH_ON, false)
        set(value) = prefs.edit().putBoolean(KEY_TURN_BLUETOOTH_ON, value).apply()

    /** Open the host's main screen when the car starts. */
    var startOnBoot: Boolean
        get() = prefs.getBoolean(KEY_START_ON_BOOT, false)
        set(value) = prefs.edit().putBoolean(KEY_START_ON_BOOT, value).apply()

    /**
     * "Wireless through the stereo's Bluetooth module (experimental)": where this stereo's
     * Bluetooth is an external module (detect/ExternalBluetoothProbe), CarLink stops blocking
     * wireless and wireless Android Auto runs its handshake through the module
     * (DeviceEnvironment.moduleRoute). Off by default: untested on hardware. It replaced "Try
     * wireless on this stereo anyway" and keeps its key.
     */
    /** Settings › Connection › Root mode (advanced): grants and projection tweaks through `su` (RootMode). */
    var rootMode: Boolean
        get() = prefs.getBoolean(KEY_ROOT_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_ROOT_MODE, value).apply()

    /** Settings › Connection › "Switch the car hotspot on" (advanced, #36): CarLink starts it when a session needs it. */
    var autoCarHotspot: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CAR_HOTSPOT, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CAR_HOTSPOT, value).apply()

    /** "Android Auto on this screen (experimental)" (Settings › Connection, advanced): Home offers DiAuto's Self Mode. */
    var androidAutoOnScreen: Boolean
        get() = prefs.getBoolean(KEY_AA_ON_SCREEN, false)
        set(value) = prefs.edit().putBoolean(KEY_AA_ON_SCREEN, value).apply()

    /**
     * Settings › Connection › "Pause the stereo's zLink" (connection/ZLinkPause). Off until the driver
     * turns it on there or with Setup's or Diagnostics' Turn off: pausing changes another app's state.
     */
    var pauseZLink: Boolean
        get() = prefs.getBoolean(KEY_PAUSE_ZLINK, false)
        set(value) = prefs.edit().putBoolean(KEY_PAUSE_ZLINK, value).apply()

    /** The driver switched the stereo's own Car Link 2.0 off here (connection/StereoCarLink): its coming back is worth telling. */
    var stereoCarLinkOff: Boolean
        get() = prefs.getBoolean(KEY_STEREO_CAR_LINK_OFF, false)
        set(value) = prefs.edit().putBoolean(KEY_STEREO_CAR_LINK_OFF, value).apply()

    /** Settings › Connection › "Act as zLink for the stereo" (FYT units only, connection/FytZLinkBridge). */
    var actAsZLink: Boolean
        get() = prefs.getBoolean(KEY_ACT_AS_ZLINK, true)
        set(value) = prefs.edit().putBoolean(KEY_ACT_AS_ZLINK, value).apply()

    /**
     * CarLink cut the FYT stereo's own Bluetooth phone link and still owes the restore
     * (connection/FytPhoneLinkCut). Written with commit(): a kill right after the cut must find it.
     */
    var fytPhoneLinkCut: Boolean
        get() = prefs.getBoolean(KEY_FYT_LINK_CUT, false)
        set(value) { prefs.edit().putBoolean(KEY_FYT_LINK_CUT, value).commit() }

    // On by default (2026-11-04): a stereo with an external module connects wirelessly through it
    // out of the box, CarPlay included; the driver can still turn it off (Settings › Connection).
    /**
     * The driver chose this screen's own (Android) Bluetooth over a detected external module (Home's
     * Bluetooth chip). CarLink then treats the stereo as one without a module.
     */
    var useAndroidBluetooth: Boolean
        get() = prefs.getBoolean(KEY_USE_ANDROID_BT, false)
        set(value) = prefs.edit().putBoolean(KEY_USE_ANDROID_BT, value).apply()

    /**
     * The driver chose the stereo's Bluetooth module (Home's chip, or Settings › Connection). CarLink
     * then uses the module even when the probe judged it a likely false positive because a phone is
     * also paired with Android's Bluetooth: on a ZLink head unit that re-pairs the iPhone with Android
     * at every start, only the module carries CarPlay's iAP2.
     */
    var useStereoBluetooth: Boolean
        get() = prefs.getBoolean(KEY_USE_STEREO_BT, false)
        set(value) = prefs.edit().putBoolean(KEY_USE_STEREO_BT, value).apply()

    var wirelessOnExternalBluetooth: Boolean
        get() = prefs.getBoolean(KEY_WIRELESS_EXTERNAL_BT, true)
        set(value) = prefs.edit().putBoolean(KEY_WIRELESS_EXTERNAL_BT, value).apply()

    /**
     * Set when the driver cancels or disconnects; cleared when they connect again, and on its own
     * after [PAUSE_MILLIS]. Keeps automatic starts from reconnecting right after the driver
     * stopped, without leaving a "paused · Resume" state behind (user feedback, 2026-10-09).
     */
    var autoConnectPaused: Boolean
        get() {
            if (!prefs.getBoolean(KEY_PAUSED, false)) return false
            val at = prefs.getLong(KEY_PAUSED_AT, 0L)
            return System.currentTimeMillis() - at in 0 until PAUSE_MILLIS
        }
        set(value) = prefs.edit().putBoolean(KEY_PAUSED, value).putLong(KEY_PAUSED_AT, System.currentTimeMillis()).apply()

    companion object {
        private const val PREFS = "carlink"
        private const val KEY_AUTO_USB = "auto_connect_usb"
        private const val KEY_AUTO_BLUETOOTH = "auto_connect_bluetooth"
        private const val KEY_START_ON_BOOT = "start_on_boot"
        private const val KEY_TURN_BLUETOOTH_ON = "turn_bluetooth_on"
        private const val KEY_WIRELESS_EXTERNAL_BT = "wireless_on_external_bluetooth"
        private const val KEY_USE_ANDROID_BT = "use_android_bluetooth"
        private const val KEY_USE_STEREO_BT = "use_stereo_bluetooth"
        private const val KEY_ROOT_MODE = "root_mode"
        private const val KEY_AUTO_CAR_HOTSPOT = "auto_car_hotspot"
        private const val KEY_AA_ON_SCREEN = "android_auto_on_screen"
        private const val KEY_PAUSE_ZLINK = "pause_zlink"
        private const val KEY_STEREO_CAR_LINK_OFF = "stereo_car_link_off"
        private const val KEY_ACT_AS_ZLINK = "act_as_zlink"
        private const val KEY_FYT_LINK_CUT = "fyt_phone_link_cut"
        private const val KEY_PAUSED_AT = "auto_connect_paused_at"
        const val PAUSE_MILLIS = 10 * 60_000L
        private const val KEY_PAUSED = "auto_connect_paused"
    }
}
