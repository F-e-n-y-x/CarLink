package com.carlink.app.ui

import android.content.Context
import com.carlink.app.ui.theme.RenderingMode
import com.carlink.app.ui.theme.ThemeMode
import com.carlink.app.ui.theme.UiProfileMode
import com.carlink.app.update.UpdatePrefs

/**
 * CarLink's own screen preferences. The connection preferences (automatic starts, the driver's
 * pause) are the backend's `settings.CarLinkPreferences`; both live in the same file ("carlink"),
 * so values stored before the split are kept.
 */
class UiPreferences(context: Context) : UpdatePrefs {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * The floating switcher over CarPlay and Android Auto (needs "Display over other apps"). Off by
     * default on a constrained unit: a translucent window over the picture can make a 1-2 plane
     * compositor draw every video frame with the GPU. The driver can still turn it on.
     */
    var floatingSwitcher: Boolean
        get() = prefs.getBoolean(KEY_FLOATING_SWITCHER,
            !com.carlink.core.connection.DeviceCapabilities.signals(app).constrained)
        set(value) = prefs.edit().putBoolean(KEY_FLOATING_SWITCHER, value).apply()

    /** A phone had its picture in CarPlay or Android Auto at least once (Home's overlay ask waits for it). */
    var projectionConnected: Boolean
        get() = prefs.getBoolean(KEY_PROJECTION_CONNECTED, false)
        set(value) = prefs.edit().putBoolean(KEY_PROJECTION_CONNECTED, value).apply()

    /** The driver said "Not now" to Home's "Display over other apps" ask; it is not shown again. */
    var overlayAskDismissed: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_ASK_DISMISSED, false)
        set(value) = prefs.edit().putBoolean(KEY_OVERLAY_ASK_DISMISSED, value).apply()

    /** The first-time setup was finished or skipped (it then runs only when the driver asks). */
    var setupDone: Boolean
        get() = prefs.getBoolean(KEY_SETUP_DONE, false)
        set(value) = prefs.edit().putBoolean(KEY_SETUP_DONE, value).apply()

    /** What the driver said this screen is in (setup's device step: CAR, TWO_WHEELER, TABLET, MOBILE); null until asked. */
    var deviceType: String?
        get() = prefs.getString(KEY_DEVICE_TYPE, null)
        set(value) = prefs.edit().putString(KEY_DEVICE_TYPE, value).apply()

    /** The first-time setup ended: Home may offer "Finish setup" until the driver opens or dismisses it. */
    var finishCard: Boolean
        get() = prefs.getBoolean(KEY_FINISH_CARD, false)
        set(value) = prefs.edit().putBoolean(KEY_FINISH_CARD, value).apply()

    /** Follow the car/system day-night mode by default (DESIGN_SPEC §5.1). */
    var themeMode: ThemeMode
        get() = enumOr(prefs.getString(KEY_THEME, null), ThemeMode.FOLLOW_SYSTEM)
        set(value) = prefs.edit().putString(KEY_THEME, value.name).apply()

    /** Car-grade or phone/tablet sizing; Auto detects the device. */
    var uiProfileMode: UiProfileMode
        get() = enumOr(prefs.getString(KEY_PROFILE, null), UiProfileMode.AUTO)
        set(value) {
            prefs.edit().putString(KEY_PROFILE, value.name).apply()
            applyScreenType(value)
        }

    /** "Interface size" of CarLink's own screens: 0.9, 1.0, 1.15 or 1.3. */
    var interfaceScale: Float
        get() = prefs.getFloat(KEY_SCALE, 1f)
        set(value) = prefs.edit().putFloat(KEY_SCALE, value).apply()

    /** Full effects or lite rendering; Automatic picks lite on low-end hardware (ui/theme/RenderingMode.kt). */
    var renderingMode: RenderingMode
        get() = enumOr(prefs.getString(KEY_RENDERING, null), RenderingMode.AUTO)
        set(value) = prefs.edit().putString(KEY_RENDERING, value.name).apply()

    /** Settings › About › "Automatically check for updates" (release builds only; update/Updates.kt). */
    override var autoCheckUpdates: Boolean
        get() = prefs.getBoolean(KEY_AUTO_UPDATES, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_UPDATES, value).apply()

    /** The release tag the driver chose "Ignore this version" for. */
    override var ignoredUpdateTag: String?
        get() = prefs.getString(KEY_IGNORED_UPDATE, null)
        set(value) = prefs.edit().putString(KEY_IGNORED_UPDATE, value).apply()

    override var lastUpdateCheckMillis: Long
        get() = prefs.getLong(KEY_LAST_UPDATE_CHECK, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_UPDATE_CHECK, value).apply()

    /** Settings › About › "Get test versions": offer GitHub pre-releases too. */
    override var testVersions: Boolean
        get() = prefs.getBoolean(KEY_TEST_VERSIONS, false)
        set(value) = prefs.edit().putBoolean(KEY_TEST_VERSIONS, value).apply()

    private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
        name?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default

    companion object {
        val INTERFACE_SCALES = listOf(0.9f, 1f, 1.15f, 1.3f)
        private const val PREFS = "carlink"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_PROFILE = "ui_profile_mode"
        private const val KEY_SCALE = "interface_scale"
        private const val KEY_RENDERING = "rendering_mode"
        private const val KEY_FLOATING_SWITCHER = "floating_switcher"
        private const val KEY_SETUP_DONE = "setup_done"
        private const val KEY_PROJECTION_CONNECTED = "projection_connected"
        private const val KEY_OVERLAY_ASK_DISMISSED = "overlay_ask_dismissed"
        private const val KEY_DEVICE_TYPE = "device_type"
        private const val KEY_FINISH_CARD = "finish_card"
        private const val KEY_AUTO_UPDATES = "update_auto_check"
        private const val KEY_IGNORED_UPDATE = "update_ignored_tag"
        private const val KEY_LAST_UPDATE_CHECK = "update_last_check"
        private const val KEY_TEST_VERSIONS = "update_test_versions"
    }
}

/** Screen type also decides how CarPlay and Android Auto fit the screen (turning picture, sizes). */
internal fun applyScreenType(mode: UiProfileMode) {
    com.carlink.core.detect.ScreenType.forcedHandheld = when (mode) {
        UiProfileMode.AUTO -> null
        UiProfileMode.CAR -> false
        UiProfileMode.HANDHELD -> true
    }
}
