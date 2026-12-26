package com.carlink.app

import android.content.res.Configuration
import android.content.res.Resources
import android.util.Log
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.HostIntegration
import com.carlink.app.engine.EngineToastFilter
import com.carlink.app.entry.HomeLauncher
import com.carlink.app.ui.HomeActivity
import com.carlink.app.ui.home.CarPlayWaitingContent
import com.carlink.core.connection.CarLinkConfig
import com.carlink.core.connection.CarLinkCore
import com.carlink.core.settings.AppLanguage
import com.shilapi.xcertplay.AppLocale
import com.shilapi.xcertplay.CarPlayHostIntegration

/**
 * One Application class for every process of the APK. It must be DiAuto's [App] because the
 * Android Auto engine casts the application context to it in ~100 places; the engine's own
 * startup only runs in the ":aa" process.
 */
class CarLinkApplication : App() {

    private val isAndroidAutoProcess: Boolean by lazy { CarLinkCore.isAndroidAutoProcess(this) }

    override fun initializesAndroidAutoEngine(): Boolean = isAndroidAutoProcess

    override fun attachBaseContext(base: android.content.Context?) {
        AppLanguage.available = Languages.available
        super.attachBaseContext(base)
    }

    /** Before Android 13 the driver's language choice reaches the app's own texts here; with one language nothing changes. */
    override fun getResources(): Resources {
        val own = super.getResources()
        return AppLanguage.resources(baseContext) ?: own
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        nameEngineTexts()
    }

    override fun onCreate() {
        // Before App.onCreate: it creates the engine's notification channels from these names.
        brandEngines()
        super.onCreate()
        // Started by the direct-boot aware USB router before unlock: preferences and files are
        // unreadable, and the router ends this process (com.carlink.core.entry.DirectBoot).
        if (com.carlink.core.entry.DirectBoot.isLocked(this)) return
        // The connection backend (:carlink-core): engine hooks, USB watching, the session log.
        CarLinkCore.install(this, CarLinkConfig(
            accessoryName = getString(R.string.app_name),
            host = HomeLauncher,
            waitingView = CarPlayWaitingContent::create,
        ))
        // Field logging for UI lag and reconnects (PERF ui/stall/net/cpu lines, docs/perf/LEDGER.md B1).
        com.carlink.core.perf.PerfProbe.install(this, engineProcess = isAndroidAutoProcess,
            probes = BuildConfig.DEBUG || BuildConfig.FIELD_BUILD)
        if (isAndroidAutoProcess) {
            // Tells the main process's floating switcher when the Android Auto picture is in front.
            com.carlink.app.switcher.ProjectionVisibility.installInEngineProcess(this)
        } else {
            // Performance experiments and the device facts for the Diagnostics export (docs/perf/).
            com.carlink.core.perf.Perf.install(this, BuildConfig.FIELD_BUILD, BuildConfig.VERSION_CODE)
            // Settings > Display > Screen type reaches detection before any session (CarPlay's turning canvas).
            com.carlink.app.ui.applyScreenType(com.carlink.app.ui.UiPreferences(this).uiProfileMode)
            // The floating switcher over CarPlay / Android Auto (and the USB switch prompt).
            com.carlink.app.switcher.SwitcherController.install(this)
        }
    }

    /**
     * The driver sees CarLink, never the engines' names: notification titles and channels, media
     * sessions, and the screens the engines open on their own (notification taps, boot launches,
     * Wi-Fi Direct returns, the projection's home button). Engine toasts are logged and dropped:
     * CarLink's Home shows the connection status itself. A toast the engine forces past its own
     * "toasts off" setting (a dead end with no other explanation) goes to Home's notice box in
     * CarLink's words (EngineToastFilter.message), or still shows where CarLink has none.
     */
    private fun brandEngines() {
        val name = getString(R.string.app_name)
        HostIntegration.homeActivity = HomeActivity::class.java
        HostIntegration.appName = name
        nameEngineTexts()
        AppLanguage.onChanged = ::nameEngineTexts
        AppLocale.hostLanguage = AppLanguage::current
        HostIntegration.mediaSessionTag = "CarLink Android Auto"
        HostIntegration.toastHandler = { context, text, forced ->
            val hint = text.toString() == context.getString(com.andrerinas.openheadunit.R.string.wifi_disconnect_toast)
            val message = if (forced) EngineToastFilter.message(text.toString(), context::getString) else null
            val shown = message == null && EngineToastFilter.shows(forced, hint)
            Log.i(TOAST_TAG, "Android Auto engine toast forced=$forced ${if (message != null) "to Home" else if (shown) "shown" else "dropped"}: ${EngineToastFilter.english(context, text.toString())}")
            message?.let { com.carlink.core.connection.EngineHints.send(context, it.name) }
            !shown
        }
        com.carlink.app.ui.HomeRequests.wireDiPlay()
        CarPlayHostIntegration.appName = name
        CarPlayHostIntegration.mediaSessionTag = "CarLink CarPlay"
        CarPlayHostIntegration.toastHandler = { context, text ->
            Log.i(TOAST_TAG, "CarPlay engine toast: ${EngineToastFilter.english(context, text.toString())}")
            true
        }
        // The car tile in Android Auto / CarPlay opens CarLink's Settings, as a car shows its own
        // screen; the phone session keeps running and comes back with the projection.
        val openCarSettings = {
            runCatching { startActivity(HomeActivity.carSettingsIntent(this)) }
                .onFailure { Log.w("CarLink", "Settings from the car tile could not open: $it") }
            Unit
        }
        HostIntegration.openCarScreen = openCarSettings
        com.shilapi.xcertplay.orchestration.CarPlayController.openCarScreen = openCarSettings
        com.shilapi.xcertplay.orchestration.CarPlayController.onBoardMfi = { answered -> com.carlink.core.connection.BoardMfi.onAsked(this, answered) }
        // The projections' own chrome (waiting screens, session menus, panels) in CarLink's look.
        com.carlink.app.engine.EngineChrome.install(this)
    }

    /** The texts the engines take once from CarLink, in the language of now. */
    private fun nameEngineTexts() {
        HostIntegration.serviceChannelName = getString(R.string.carlink_notification_channel_android_auto)
        // Android Auto's Quick Settings is DiAuto's own settings screen; CarLink Settings owns them.
        HostIntegration.exitMenuHomeLabel = getString(R.string.carlink_engine_open_carlink)
    }

    private companion object {
        const val TOAST_TAG = "CarLink-EngineToast"
    }
}
