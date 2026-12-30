package com.carlink.core.connection

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import com.andrerinas.openheadunit.HostIntegration
import com.andrerinas.openheadunit.connection.WifiDirectManager
import com.carlink.core.connection.aa.AaProtocol
import com.carlink.core.connection.aa.AaSessionTracker
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.settings.WirelessPath
import com.shilapi.xcertplay.CarPlayHostIntegration.HostState
import com.shilapi.xcertplay.network.WirelessStartupException
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import com.shilapi.xcertplay.network.WifiDirectSupport as EngineWifiDirect

/**
 * "This screen has no Wi-Fi Direct" (#11) is learned from what the engines really report: DiPlay's own
 * exception and DiAuto's own createGroup failure, not texts copied here, which went stale once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WifiDirectSupportTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val hooks = FakeCarPlayHooks()
    private val engineEvents = mutableListOf<Pair<String, String?>>()

    @Before fun aScreenThatListsWifiDirect() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_WIFI_DIRECT, true)
        assertTrue(WifiDirectSupport.supported(app))
    }

    @After fun reset() { HostIntegration.onEngineEvent = null }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** A CarPlay start that ends in [status], through the adapter, as CarPlayController reports it. */
    private fun carPlayFails(status: CarPlayStatus.Failed) {
        CarPlayAdapter(hooks, onFailure = { WifiDirectSupport.noteFailure(app, it) })
            .start(SessionPlan(Engine.CARPLAY, Transport.WIRELESS, WirelessPath.WIFI_DIRECT, "AA:BB:CC:DD:EE:FF", "iPhone")) {}
        hooks.status(CarPlayStatus.StartingHotspot)
        hooks.host(HostState.RetriesStopped(status, status.startupFailure ?: WirelessStartupFailure.HOTSPOT_NOT_READY, 0, exhausted = true))
        idle()
    }

    /** What CarPlayController.fail makes of [thrown] once startHotspot has wrapped it. */
    private fun reported(thrown: WirelessStartupException) = CarPlayStatus.Failed(
        "Could not establish WIFI_P2P hotspot: ${thrown.message}", startupFailure = thrown.reason, knownCause = thrown.knownCause)

    @Test fun carPlaysUnsupportedFailureIsLearnedAndForgottenOnceWifiDirectConnects() {
        carPlayFails(reported(EngineWifiDirect.unsupported()))
        assertFalse(WifiDirectSupport.supported(app))
        WifiDirectSupport.connected(app)
        assertTrue(WifiDirectSupport.supported(app))
    }

    @Test fun aTransientCarPlayFailureIsNotLearned() {
        carPlayFails(CarPlayStatus.Failed("Could not establish WIFI_P2P hotspot: Wi-Fi P2P createGroup failed: Wi-Fi P2P is busy (code=2)",
            startupFailure = WirelessStartupFailure.HOTSPOT_NOT_READY))
        assertTrue(WifiDirectSupport.supported(app))
    }

    /** DiAuto's own last createGroup attempt, refused with [reason]; its event goes to the adapter as ":aa" sends it. */
    private fun androidAutoCreateFails(reason: Int) {
        HostIntegration.onEngineEvent = { _, kind, detail -> engineEvents += kind.name to detail }
        val p2p = app.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
        val channel = p2p.initialize(app, Looper.getMainLooper(), null)
        val manager = WifiDirectManager(app)
        val ownership = WifiDirectManager::class.java.getDeclaredField("sessionOwnership").apply { isAccessible = true }.get(manager)
        ownership.javaClass.getMethod("start").invoke(ownership)
        shadowOf(p2p).setNextActionFailure(reason)
        WifiDirectManager::class.java.getDeclaredMethod("standardCreateGroup", WifiP2pManager::class.java,
            WifiP2pManager.Channel::class.java, Int::class.java, String::class.java)
            .apply { isAccessible = true }.invoke(manager, p2p, channel, 99, "test")
        idle()
        val (kind, detail) = engineEvents.single { it.first == HostIntegration.EngineEvent.WIFI_DIRECT_GROUP_FAILED.name }
        val adapter = AndroidAutoAdapter(app, { com.carlink.core.settings.VehicleProfile.GENERIC }, {}, { false },
            android.os.SystemClock::elapsedRealtime, AaSessionTracker.Limits(), 20_000, removeLeftoverGroup = { it() })
        adapter.start(SessionPlan(Engine.ANDROID_AUTO, Transport.WIRELESS, WirelessPath.WIFI_DIRECT, "AA:BB:CC:DD:EE:FF", "Pixel")) {}
        app.sendBroadcast(Intent(AaProtocol.ACTION_EVENT).setPackage(app.packageName)
            .putExtra(AaProtocol.EXTRA_KIND, kind).putExtra(AaProtocol.EXTRA_DETAIL, detail))
        idle()
        adapter.release()
    }

    @Test fun androidAutosUnsupportedFailureIsLearned() {
        androidAutoCreateFails(WifiP2pManager.P2P_UNSUPPORTED)
        assertFalse(WifiDirectSupport.supported(app))
    }

    @Test fun aBusyOrFailedGroupInAndroidAutoIsNotLearned() {
        androidAutoCreateFails(WifiP2pManager.BUSY)
        assertTrue(WifiDirectSupport.supported(app))
        engineEvents.clear()
        androidAutoCreateFails(WifiP2pManager.ERROR)
        assertTrue(WifiDirectSupport.supported(app))
    }
}
