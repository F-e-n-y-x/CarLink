package com.carlink.app.ui.home

import android.content.Context
import android.content.Intent
import android.view.View
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.carlink.core.connection.Connection
import com.carlink.core.connection.SessionState
import com.carlink.core.connection.toLinkState
import com.shilapi.xcertplay.AirPlayPersistence
import com.carlink.core.core.PhoneKind
import com.carlink.core.detect.PairedPhone
import com.carlink.app.ui.NetworkPreview
import com.carlink.core.core.LinkProblem
import com.carlink.core.detect.PhonesRepository
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.carlink.core.settings.CarLinkPreferences
import com.carlink.core.settings.Picture
import com.carlink.core.settings.UnifiedSettingsStore
import com.carlink.app.ui.UiPreferences
import com.carlink.app.ui.ConnectionPrefs
import com.carlink.app.ui.HomeActivity
import com.carlink.app.ui.HomeState
import com.carlink.app.ui.Route
import com.carlink.app.ui.theme.CarLinkTheme
import com.carlink.app.ui.theme.UiProfileDetector

/**
 * What CarPlay's projection window shows until the picture appears: Home's own connecting,
 * retrying and failure screen, from the same session state, so an iPhone looks exactly like an
 * Android phone while connecting (design/REBUILD_V2.md §7; DIPLAY.md F2).
 */
object CarPlayWaitingContent {
    /** The waiting view for [com.carlink.core.connection.CarLinkConfig.waitingView]. */
    fun create(context: Context): View = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        val session = Connection.get(context)
        val preferences = UiPreferences(context)
        val connectionPrefs = CarLinkPreferences(context)
        val actions = object : HomeActions {
            override fun disconnect() = session.disconnect()
            override fun retry() { HomeMessages.onDriverRequest(); session.retry() }
            override fun dismissFailure() { session.dismissFailure(); openHome(context) }
            override fun connectDirectOnce() { HomeMessages.onDriverRequest(); session.connectDirectOnce() }
            override fun retryUsualWay() { HomeMessages.onDriverRequest(); session.retryUsualWay() }
            override fun openHome() = openHome(context)
            override fun connect(phone: PairedPhone) = openHome(context)
            override fun connectAs(phone: PairedPhone, kind: PhoneKind) = openHome(context)
            override fun navigate(route: Route) { context.startActivity(homeIntent(context, route)) }
            override fun fix(problem: LinkProblem) = openHome(context)
            override fun openBluetoothSettings() = openSheet(context, HomeSheet.BLUETOOTH)
            override fun openPhones() = openSheet(context, HomeSheet.PHONES)
            override fun openNetwork() = openSheet(context, HomeSheet.NETWORK)
            // No report is built here; Home has it.
            override fun reportProblem() = openHome(context)
            override fun turnOnDirectVideo() {
                AirPlayPersistence.saveDirectVideoOutput(context, true)
                HomeMessages.post(HomeMessage.DIRECT_VIDEO_ON)
                session.retry()
            }
        }
        HomeMessages.onSession(session.state.value)
        setContent {
            val state by session.state.collectAsStateWithLifecycle()
            LaunchedEffect(state) { HomeMessages.onSession(state) }
            // The real Bluetooth state and phones for the strip and the dock, while the view is shown.
            val repository = remember { PhonesRepository(context) }
            DisposableEffect(repository) {
                repository.start()
                onDispose { repository.stop() }
            }
            val phones by repository.phones.collectAsStateWithLifecycle()
            val bluetooth by repository.availability.collectAsStateWithLifecycle()
            val profile = UiProfileDetector.detect(context, preferences.uiProfileMode)
            CarLinkTheme(profile, preferences.themeMode, preferences.interfaceScale,
                com.carlink.app.ui.theme.RenderingPolicy.lite(context, preferences.renderingMode)) {
                val settings = remember(state) { UnifiedSettingsStore(context).load() }
                val link = state.toLinkState(AirPlayPersistence.loadDirectVideoOutput(context))
                // The session's own phone: the paired one, or (USB has no Bluetooth address) one named by the session.
                val active = state as? SessionState.Active
                val phone = active?.request?.let { request ->
                    phones.firstOrNull { it.address.equals(request.phoneAddress, ignoreCase = true) }
                        ?: PairedPhone(request.phoneAddress ?: "", request.phoneName ?: "iPhone", PhoneKind.IPHONE,
                            connected = request.phoneAddress != null)
                }
                HomeContent(
                    HomeUi(
                        home = HomeState(link, phones, bluetooth, phone, null),
                        connection = ConnectionPrefs(connectionPrefs.autoConnectUsb, connectionPrefs.autoConnectBluetooth,
                            connectionPrefs.startOnBoot, connectionPrefs.autoConnectPaused),
                        network = (link.path ?: active?.path)?.let { NetworkPreview(path = it, ssid = null, method = settings.connectionMethod) },
                        permissionsNeeded = false,
                        message = HomeMessages.current.collectAsStateWithLifecycle().value,
                        lightPicture = settings.picture == Picture.LIGHT,
                        carLinkApp = remember(state) { link.problem == LinkProblem.EXTERNAL_MODULE && carLinkAppEnabled(context) },
                    ),
                    actions,
                    ownSheets = false,
                )
            }
        }
    }

    /**
     * Fixes and settings live in CarLink's Home; the attempt keeps its state there. Settings opens
     * Settings itself (as the car tile does; Back returns to Home's progress), not Home's front page.
     */
    internal fun homeIntent(context: Context, route: Route = Route.HOME): Intent =
        (if (route == Route.SETTINGS) HomeActivity.carSettingsIntent(context)
        else HomeActivity.intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))

    /** Home with the tapped status's own sheet open, so a tap on Phones shows the phones. */
    internal fun sheetIntent(context: Context, sheet: HomeSheet): Intent = homeIntent(context).putExtra("page", sheet.page)

    private fun openSheet(context: Context, sheet: HomeSheet) = context.startActivity(sheetIntent(context, sheet))

    private fun openHome(context: Context) = context.startActivity(homeIntent(context))
}
