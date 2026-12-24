package com.carlink.app.ui

import android.app.Application
import android.os.Looper
import com.carlink.app.ui.home.HomeMessage
import com.carlink.app.ui.home.HomeMessages
import com.carlink.core.connection.Connection
import com.carlink.core.connection.FailureReason
import com.carlink.core.connection.SessionManager
import com.carlink.core.connection.SessionRequest
import com.carlink.core.connection.SessionState
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.settings.CarLinkPreferences
import com.carlink.core.settings.ConnectionMethod
import com.carlink.core.settings.WirelessPath
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.UsbChargingCurrent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What saving Wi-Fi details, keeping Wi-Fi Direct and choosing less charging do to the session and the settings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class CarLinkViewModelWifiTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val session get() = Connection.get(app)
    private lateinit var vm: CarLinkViewModel

    @Before fun setUp() {
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        show(SessionState.Idle)
        vm = CarLinkViewModel(app)
        idle()
    }

    @After fun tearDown() { session.stop(); idle(); HomeMessages.close() }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** The session as if an attempt had ended this way; no engine runs here. */
    private fun show(state: SessionState) {
        val field = SessionManager::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(session) as MutableStateFlow<SessionState>).value = state
        idle()
    }

    /** A blocked start waits for the stereo too: it checked again at once and the phone got details nobody broadcast yet. */
    @Test fun aBlockedStartWaitsForTheHotspotToo() {
        val before = SessionState.Blocked(failed(Transport.WIRELESS).request, listOf(com.carlink.core.connection.Problem.CAR_HOTSPOT_DETAILS))
        show(before)
        whileTheHotspotWaits {
            vm.saveCarHotspot("MyCar", "drive2024"); idle()
            assertSame(before, session.state.value)
        }
        waitUntil("it checks again") { session.state.value !== before }
    }

    private fun failed(transport: Transport) = SessionState.Failed(
        SessionRequest(Engine.CARPLAY, transport, "AA:BB:CC:00:00:01".takeIf { transport == Transport.WIRELESS }, "iPhone"),
        WirelessPath.SAME_WIFI.takeIf { transport == Transport.WIRELESS }, FailureReason.PHONE_REFUSED_WIFI, null)

    /** The hotspot is read and written on another thread. */
    private fun waitUntil(what: String, done: () -> Boolean) {
        val until = System.nanoTime() + 20_000_000_000L
        while (!done()) {
            assertTrue(what, System.nanoTime() < until)
            Thread.sleep(20); idle()
        }
    }

    /** [block] while the hotspot can be neither read nor written: every thread that could do it waits. */
    private fun whileTheHotspotWaits(block: () -> Unit) {
        val busy = CountDownLatch(64)
        val free = CountDownLatch(1)
        repeat(64) { CoroutineScope(Dispatchers.IO).launch { busy.countDown(); free.await() } }
        assertTrue(busy.await(20, TimeUnit.SECONDS))
        try { block() } finally { free.countDown() }
    }

    @Test fun savingAPasswordWithNothingUnderWayOnlySaves() {
        CarLinkPreferences(app).autoConnectPaused = true
        vm.useWifi(ConnectionMethod.SAME_WIFI, "Home Wi-Fi", "drive2024", null); idle()
        assertEquals(ConnectionMethod.SAME_WIFI, vm.unified.value.connectionMethod)
        assertEquals("Home Wi-Fi" to "drive2024", vm.unified.value.homeWifi.let { it.ssid to it.password })
        assertEquals(SessionState.Idle, session.state.value)
        assertTrue("the driver's pause stays", CarLinkPreferences(app).autoConnectPaused)
    }

    @Test fun savingAPasswordStartsAFailedWirelessConnectionAgain() {
        val before = failed(Transport.WIRELESS)
        show(before)
        vm.useWifi(ConnectionMethod.SAME_WIFI, "Home Wi-Fi", "drive2024", null)
        assertFalse("${session.state.value}", session.state.value === before)
    }

    @Test fun savingWifiLeavesAFailedCableConnectionAlone() {
        val before = failed(Transport.USB)
        show(before)
        vm.useWifi(ConnectionMethod.SAME_WIFI, "Home Wi-Fi", "drive2024", null); idle()
        vm.saveSameWifi("Garage", "drive2025"); idle()
        assertSame(before, session.state.value)
        val toasts = org.robolectric.shadows.ShadowToast.shownToastCount()
        vm.saveCarHotspot("MyCar", "drive2024")
        waitUntil("the hotspot was written or refused") { org.robolectric.shadows.ShadowToast.shownToastCount() > toasts }
        assertSame(before, session.state.value)
    }

    @Test fun aNewHotspotPasswordConnectsOnlyAfterTheStereoWasAskedToUseIt() {
        val before = failed(Transport.WIRELESS)
        show(before)
        whileTheHotspotWaits {
            vm.saveCarHotspot("MyCar", "drive2024"); idle()
            assertSame("the stereo does not have it yet", before, session.state.value)
        }
        // Nothing here lets CarLink write it: the connection goes on all the same.
        waitUntil("the connection starts again") { session.state.value !== before }
        assertEquals("MyCar" to "drive2024", vm.unified.value.carHotspot.let { it.ssid to it.password })
    }

    @Test fun choosingTheCarHotspotSavesTypeAndPasswordAndThenConnects() {
        val before = failed(Transport.WIRELESS)
        show(before)
        whileTheHotspotWaits {
            vm.useWifi(ConnectionMethod.CAR_HOTSPOT, "MyCar", "drive2024", null); idle()
            assertEquals(ConnectionMethod.CAR_HOTSPOT, vm.unified.value.connectionMethod)
            assertSame(before, session.state.value)
        }
        waitUntil("the connection starts again") { session.state.value !== before }
    }

    @Test fun keepingWifiDirectSavesItAndSaysSo() {
        vm.updateSettings { it.copy(connectionMethod = ConnectionMethod.SAME_WIFI) }
        HomeMessages.post(HomeMessage.DIRECT_ONCE)
        vm.keepWifiDirect(); idle()
        assertEquals(ConnectionMethod.WIFI_DIRECT, vm.unified.value.connectionMethod)
        assertEquals(HomeMessage.DIRECT_KEPT, HomeMessages.current.value)
    }

    @Test fun lessChargingIsSavedAndTheCableConnectionStartsAgain() {
        val before = failed(Transport.USB)
        show(before)
        vm.setUsbCharging(UsbChargingCurrent.LOW)
        assertEquals(UsbChargingCurrent.LOW, AirPlayPersistence.loadUsbChargingCurrent(app))
        assertFalse("${session.state.value}", session.state.value === before)
    }
}
