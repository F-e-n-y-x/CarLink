package com.carlink.app.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.carlink.core.connection.Connection
import com.carlink.core.entry.UsbWatcher
import com.carlink.core.settings.AppLanguage
import com.carlink.app.ui.theme.CarLinkTheme
import com.carlink.app.ui.theme.SystemBarsFollowTheme
import com.carlink.app.ui.theme.UiProfileDetector
import com.carlink.app.ui.update.UpdateDialog
import com.carlink.app.ui.update.UpdateDialogActions
import com.carlink.app.ui.home.HomeSheet
import com.carlink.app.update.UpdatePolicy
import com.carlink.app.update.UpdateState
import com.carlink.app.update.Updates
import com.carlink.app.update.showsDialog

/** CarLink's launcher and hub. Hosts every CarLink screen (see ui/CarLinkApp.kt). */
class HomeActivity : ComponentActivity() {
    private val vm: CarLinkViewModel by viewModels()

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Read before consumeRequests/consumeCarSettings remove the page extra.
        val launch = LaunchIntoProjection.launchOf(this, intent)
        if (savedInstanceState == null) { consumeRequests(intent); consumeCarSettings(intent) }
        else HomeRequests.take(intent) // a recreation never repeats a request
        openProjectionOnLaunch(launch, recreated = savedInstanceState != null, how = "create")
        if (savedInstanceState == null) com.carlink.core.connection.BluetoothPower.turnOnIfWanted(this)
        setContent {
            val display by vm.display.collectAsStateWithLifecycle()
            val profile = remember(display.uiProfileMode) { UiProfileDetector.detect(this, display.uiProfileMode) }
            CarLinkTheme(profile, display.themeMode, display.interfaceScale, display.liteRendering) {
                SystemBarsFollowTheme()
                androidx.compose.foundation.layout.Box {
                    CarLinkApp(vm, onExitToCarHome = ::exitToCarHome)
                    UpdatePrompt()
                }
            }
        }
    }

    /**
     * The update dialog. An offer waits while a projection session is starting or running (or a
     * phone switch is asked), while Home shows a failure or asks something else ([UpdatePolicy.offerNow]),
     * and opens only over Home or About ([offersUpdateOn]); a download the driver started stays over any screen.
     */
    @androidx.compose.runtime.Composable
    private fun UpdatePrompt() {
        val updater = remember { Updates.get(this) }
        val state by updater.state.collectAsStateWithLifecycle()
        val connection = remember { Connection.get(this) }
        val session by connection.state.collectAsStateWithLifecycle()
        val pendingSwitch by connection.pendingSwitch.collectAsStateWithLifecycle()
        val route by vm.route.collectAsStateWithLifecycle()
        val choice by connection.pendingChoice.collectAsStateWithLifecycle()
        val directRestarted by vm.directRestarted.collectAsStateWithLifecycle()
        val quiet = UpdatePolicy.offerNow(session, pendingSwitch, choice != null || directRestarted, route == Route.HOME) && offersUpdateOn(route)
        if (!state.showsDialog || (state is UpdateState.Available && !quiet)) return
        val actions = remember(updater) {
            object : UpdateDialogActions {
                override fun ignore() = updater.ignore()
                override fun later() = updater.later()
                override fun download() = updater.download()
                override fun cancel() = updater.cancel()
                override fun openSettings() = updater.openInstallPermission()
                override fun installManually() = updater.installManually()
                override fun dismiss() = updater.dismiss()
            }
        }
        UpdateDialog(state, updater.current.toString(), actions)
    }

    override fun onPause() {
        window.decorView.removeCallbacks(autoUpdateCheck)
        super.onPause()
    }

    /**
     * At most every 6 hours, with Home in front, set up done and no session (UpdatePolicy).
     * Looks again every minute while CarLink stays open: the internet may come up later than the stereo.
     */
    private val autoUpdateCheck = object : Runnable {
        override fun run() {
            window.decorView.postDelayed(this, UPDATE_CHECK_REPEAT_MILLIS)
            if (!UiPreferences(this@HomeActivity).setupDone) return
            val connection = Connection.get(this@HomeActivity)
            val quiet = UpdatePolicy.sessionQuiet(connection.state.value, connection.pendingSwitch.value)
            Updates.get(this@HomeActivity).maybeAutoCheck(quiet, online = hasInternet())
        }
    }

    /** A network that offers internet; unreadable counts as yes. */
    private fun hasInternet(): Boolean = runCatching {
        val connectivity = getSystemService(android.net.ConnectivityManager::class.java)
        connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(true)

    override fun onResume() {
        super.onResume()
        // After Connection.onHomeShown below had its chance to start a session, and after startup.
        window.decorView.removeCallbacks(autoUpdateCheck)
        window.decorView.postDelayed(autoUpdateCheck, UPDATE_CHECK_DELAY_MILLIS)
        // After the first frames: the ":aa" process start competes with Home's first draw (CarLinkApplication.deferStartupWork).
        window.decorView.postDelayed({ Connection.prewarm(this) }, PREWARM_DELAY_MILLIS)
        Connection.onHomeShown(this)
        vm.refreshPhones()
        UsbWatcher.get(this).start()
    }

    /** Back on Home goes to the car's own launcher, as DiAuto's "Car home" did. */
    private fun exitToCarHome() {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(home) }.onFailure { moveTaskToBack(true) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Activity.getReferrer reads getIntent()'s referrer extras first: without this, a referrer left
        // on the intent that created Home would make CarLink's own Home buttons look like another app.
        setIntent(intent)
        val launch = LaunchIntoProjection.launchOf(this, intent)
        consumeRequests(intent)
        consumeCarSettings(intent)
        openProjectionOnLaunch(launch, recreated = false, how = "new intent")
    }

    /**
     * The launcher icon (or a wheel button mapped to "open CarLink") during a connected session goes
     * back to that projection, the same way as Home's "Return to …" (#176). Home stays underneath,
     * one tap away on the projection's CarLink button.
     */
    private fun openProjectionOnLaunch(launch: LaunchIntoProjection.Launch?, recreated: Boolean, how: String) {
        val decision = LaunchIntoProjection.decide(launch, recreated,
            Connection.get(this).state.value, com.carlink.app.switcher.ProjectionVisibility.front.value.projections)
        // Every start from outside (not a recreation): shows what a launcher or wheel app sends (#176).
        if (!recreated) com.carlink.core.diagnostics.EventLog.add("Home", LaunchIntoProjection.logLine(how, launch, decision))
        if (decision == LaunchIntoProjection.Decision.PROJECTION) vm.returnToProjection(this)
    }

    /**
     * The car tile in CarPlay / Android Auto opens Settings; the phone session keeps running.
     * CarPlay's waiting view opens one of Home's sheets ([HomeSheet]).
     */
    private fun consumeCarSettings(intent: Intent) {
        val page = intent.getStringExtra("page")
        val sheet = HomeSheet.of(page)
        if (page != PAGE_SETTINGS && sheet == null) return
        intent.removeExtra("page")
        if (sheet != null) vm.homeSheet.value = sheet else vm.settingsFromCar.value = true
    }

    /**
     * Requests only CarLink may make, honoured only when they came through its non-exported
     * HomeActionActivity (HomeRequests); another app's copies are dropped.
     * - A phone SystemEventReceiver identified: start its engine now that CarLink is in front.
     * - DiPlay's page=wireless-recovery ("Reset CarPlay Wi-Fi"): stop the attempt and remove any
     *   Wi-Fi Direct group it left, so the next Connect starts clean.
     */
    private fun consumeRequests(intent: Intent) {
        for (request in HomeRequests.take(intent)) when (request) {
            is HomeRequests.Request.AutoPhone -> Connection.onBluetoothPhone(this, request.address, request.kind, request.name)
            HomeRequests.Request.WifiRecovery -> {
                Connection.get(this).stop()
                val app = applicationContext
                Thread({ com.carlink.core.engine.WifiDirectReset.removeGroup(app) }, "carlink-wifi-recovery").start()
            }
        }
    }

    companion object {
        const val EXTRA_AUTO_PHONE_ADDRESS = "com.carlink.app.extra.AUTO_PHONE_ADDRESS"
        const val EXTRA_AUTO_PHONE_KIND = "com.carlink.app.extra.AUTO_PHONE_KIND"
        const val EXTRA_AUTO_PHONE_NAME = "com.carlink.app.extra.AUTO_PHONE_NAME"
        private const val PREWARM_DELAY_MILLIS = 2_500L
        private const val UPDATE_CHECK_DELAY_MILLIS = 8_000L
        private const val UPDATE_CHECK_REPEAT_MILLIS = 60_000L
        fun intent(context: Context): Intent = Intent(context, HomeActivity::class.java)

        /** DiPlay's page name for its settings, also used by CarPlay's "CarLink settings" menu button. */
        private const val PAGE_SETTINGS = "settings"

        /** Settings over a running projection, for the engines' car tile (CarLinkApplication). */
        fun carSettingsIntent(context: Context): Intent = intent(context).putExtra("page", PAGE_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
    }
}
