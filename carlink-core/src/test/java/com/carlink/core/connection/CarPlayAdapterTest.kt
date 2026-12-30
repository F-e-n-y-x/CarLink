package com.carlink.core.connection

import android.app.Application
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Looper
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.settings.WirelessPath
import com.shilapi.xcertplay.CarPlayHostIntegration.HostState
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.orchestration.WirelessStartupTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class CarPlayAdapterTest {

    private val hooks = FakeCarPlayHooks()
    private val adapter = CarPlayAdapter(hooks)
    private val events = mutableListOf<AdapterEvent>()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private val wirelessPlan = SessionPlan(Engine.CARPLAY, Transport.WIRELESS, WirelessPath.SAME_WIFI,
        phoneAddress = "AA:BB:CC:DD:EE:FF", phoneName = "iPhone")

    @Test fun startSelectsThePhoneAndOpensTheHost() {
        adapter.start(wirelessPlan) { events += it }
        idle()
        assertEquals("AA:BB:CC:DD:EE:FF" to "iPhone", hooks.selected)
        assertEquals(true, hooks.wireless)
        assertEquals(listOf<Intent?>(null), hooks.opened)
        assertEquals(listOf<AdapterEvent>(AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE)), events)
        assertTrue(adapter.hasSession())
    }

    @Test fun usbPassesTheAttachIntentAndForcesWired() {
        val attach = Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED)
        adapter.start(SessionPlan(Engine.CARPLAY, Transport.USB, null, null, null, usbAttach = attach)) { events += it }
        idle()
        assertEquals(false, hooks.wireless)
        assertEquals(listOf<Intent?>(attach), hooks.opened)
        assertEquals(null, hooks.selected)
    }

    @Test fun nullStatusKeepsTheSession() {
        adapter.start(wirelessPlan) { events += it }
        hooks.status(CarPlayStatus.RunningWireless)
        hooks.status(null) // DiPlay's internal restart (F13)
        idle()
        assertEquals(AdapterEvent.Progress(2, 4, ProgressStage.HANDSHAKE), events.last())
        assertTrue(adapter.hasSession())
    }

    @Test fun firstTcpTimeoutRetriesThenFails() {
        adapter.start(wirelessPlan) { events += it }
        val failed = CarPlayStatus.Failed("No AirPlay TCP after CarPlay StartSession", startupFailure = WirelessStartupFailure.FIRST_TCP_TIMEOUT)
        hooks.status(CarPlayStatus.RunningWireless)
        // Host state first, then the bus copy: the order CarPlayController.onStatus delivers them.
        hooks.host(HostState.Retrying(1, 5, 2_000L, failed, "r"))
        hooks.status(failed)
        idle()
        assertEquals(AdapterEvent.Retrying(1, FailureReason.PHONE_NEVER_REACHED_CAR), events.last())
        hooks.host(HostState.RetriesStopped(failed, WirelessStartupFailure.FIRST_TCP_TIMEOUT, 5, exhausted = true))
        idle()
        assertEquals(AdapterEvent.Failed(FailureReason.PHONE_NEVER_REACHED_CAR, failed.message), events.last())
        assertEquals(0, hooks.listening) // terminal: no more events
        assertTrue(adapter.hasSession()) // the host still shows its exhausted state until stop()
    }

    @Test fun connectedAtTheFirstFrameAndEndedWhenTheDriverDisconnects() {
        adapter.start(wirelessPlan) { events += it }
        hooks.status(CarPlayStatus.WirelessActive)
        hooks.host(HostState.FirstFrame)
        idle()
        assertEquals(AdapterEvent.Connected, events.last())
        hooks.session = false
        hooks.host(HostState.Closed) // DiPlay's notification Disconnect
        idle()
        assertEquals(AdapterEvent.Ended(byUser = true), events.last())
    }

    @Test fun stopCompletesOnlyAfterTeardown() {
        adapter.start(wirelessPlan) { events += it }
        idle()
        var stopped = false
        adapter.stop { stopped = true }
        idle()
        assertFalse(stopped)
        assertTrue(adapter.hasSession())
        hooks.host(HostState.Closed) // the teardown's own Closed is not an event after stop()
        hooks.finishTeardown()
        idle()
        assertTrue(stopped)
        assertFalse(adapter.hasSession())
        assertFalse(events.any { it is AdapterEvent.Ended })
    }

    @Test fun stopWithNothingRunningCompletesAtOnce() {
        var stopped = false
        adapter.stop { stopped = true }
        idle()
        assertTrue(stopped)
    }

    @Test fun startWaitsForAPreviousTeardown() {
        hooks.session = true // a previous session is still closing
        adapter.start(wirelessPlan) { events += it }
        idle()
        assertTrue(hooks.opened.isEmpty())
        hooks.finishTeardown()
        idle()
        assertEquals(1, hooks.opened.size)
    }

    @Test fun aStopCancelsAStartQueuedBehindATeardown() {
        // A stop that timed out, a start queued behind DiPlay's teardown, then the driver's Disconnect:
        // the queued start opened CarPlay after the Disconnect, a session nobody stopped.
        hooks.session = true
        adapter.start(wirelessPlan) { events += it }
        adapter.stop {}
        hooks.finishTeardown()
        idle()
        assertTrue("nothing opens after the stop", hooks.opened.isEmpty())
    }

    @Test fun aHostThatCannotOpenFails() {
        hooks.openError = IllegalStateException("background start blocked")
        adapter.start(wirelessPlan) { events += it }
        idle()
        assertEquals(AdapterEvent.Failed(FailureReason.ENGINE, "background start blocked"), events.last())
    }

    @Test fun wirelessMilestonesBecomeProgressUntilTheSessionEnds() {
        // RELIABILITY_AUDIT K4: the Wi-Fi details and the first AirPlay TCP are steps 3 and 4.
        adapter.start(wirelessPlan) { events += it }
        hooks.status(CarPlayStatus.RunningWireless)
        hooks.milestones!!(WirelessStartupTimeline.Phase.WIFI_CONFIG)
        hooks.milestones!!(WirelessStartupTimeline.Phase.TCP_ACCEPTED)
        idle()
        assertEquals(listOf(ProgressStage.WAITING_FOR_PHONE, ProgressStage.HANDSHAKE, ProgressStage.JOINING_WIFI,
            ProgressStage.STARTING_PROJECTION), events.map { (it as AdapterEvent.Progress).stage })
        hooks.host(HostState.Closed)
        idle()
        assertEquals("no listener once the session is over", null, hooks.milestones)
    }

    // --- CarPlayLinkWatch on Wi-Fi Direct (tablet 2026-10-20) ------------------------------------

    private val directPlan = wirelessPlan.copy(path = WirelessPath.WIFI_DIRECT)
    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))

    @Test fun aJoinedIphoneWithoutStartSessionIsReportedStuckWithinFourSeconds() {
        adapter.start(directPlan) { events += it }; idle()
        assertTrue(hooks.wifiHeld)
        hooks.milestones!!(WirelessStartupTimeline.Phase.WIFI_CONFIG)
        hooks.milestones!!(WirelessStartupTimeline.Phase.PEER_ASSOCIATED); idle()
        advance(4_600)
        assertEquals(AdapterEvent.Stalled::class, events.last()::class)
        assertEquals(FailureReason.PHONE_NEVER_REACHED_CAR, (events.last() as AdapterEvent.Stalled).reason)
    }

    @Test fun anIphoneThatNeverJoinsIsReportedStuck() {
        adapter.start(directPlan) { events += it }; idle()
        hooks.milestones!!(WirelessStartupTimeline.Phase.WIFI_CONFIG)
        hooks.milestones!!(WirelessStartupTimeline.Phase.START_SESSION); idle()
        advance(9_600)
        assertEquals(FailureReason.PHONE_DID_NOT_JOIN, (events.last() as AdapterEvent.Stalled).reason)
    }

    @Test fun anIphoneGoneFromWifiAndBluetoothEndsTheSessionInAboutTwoSeconds() {
        adapter.start(directPlan) { events += it }; idle()
        hooks.clients!!(1, 1); hooks.host(HostState.FirstFrame); idle()
        hooks.clients!!(0, 0); idle()
        advance(2_600)
        assertEquals(AdapterEvent.Ended(byUser = false), events.last())
    }

    @Test fun anIphoneGoneFromWifiButStillOnBluetoothGetsOneFreshAttempt() {
        hooks.linked = true
        adapter.start(directPlan) { events += it }; idle()
        hooks.clients!!(1, 1); hooks.host(HostState.FirstFrame); idle()
        hooks.clients!!(0, 0); idle()
        advance(2_600)
        assertEquals(FailureReason.LINK_TOO_WEAK, (events.last() as AdapterEvent.Stalled).reason)
    }

    // --- Wired drops (#97) -----------------------------------------------------------------------

    private val usbPlan = SessionPlan(Engine.CARPLAY, Transport.USB, null, null, null, usbAttach = Intent())
    private val usbmux = CarPlayStatus.Failed("Android could not queue USBMUX read request (api=29)")
    private fun dropsAgain() { hooks.host(HostState.Retrying(1, null, 2_000L, usbmux, "r")); idle() }

    @Test fun aWiredSessionThatKeepsLosingTheIphoneCountsAsDropping() {
        WiredDrops.clear()
        adapter.start(usbPlan) { events += it }
        hooks.status(CarPlayStatus.RunningControl); hooks.host(HostState.FirstFrame)
        dropsAgain()
        assertFalse(WiredDrops.repeated())
        hooks.status(CarPlayStatus.RunningControl); hooks.wiredStart!!() // gone right after start-session
        dropsAgain()
        assertFalse("not back yet: the driver may have pulled the cable", WiredDrops.repeated())
        hooks.status(CarPlayStatus.WaitingForIphone); idle()
        assertFalse(WiredDrops.repeated())
        hooks.status(CarPlayStatus.SelectingConfiguration); idle()
        assertTrue(WiredDrops.repeated())
        WiredDrops.clear()
    }

    @Test fun aCableTheDriverPullsIsNotADrop() {
        WiredDrops.clear()
        repeat(3) {
            adapter.start(usbPlan) { events += it }
            hooks.status(CarPlayStatus.RunningControl); hooks.host(HostState.FirstFrame)
            dropsAgain()
            adapter.stop {} // SessionManager.usbGoneCheck: the phone is off the cable
            hooks.finishTeardown(); idle()
        }
        assertFalse(WiredDrops.repeated())
    }

    @Test fun anIphoneThatNeverGotToStartIsNotADrop() {
        WiredDrops.clear()
        adapter.start(usbPlan) { events += it }
        repeat(3) { hooks.status(CarPlayStatus.RunningControl); dropsAgain() }
        assertFalse(WiredDrops.repeated())
    }

    @Test fun noDropsAreCountedWhileTheIphoneAlreadyChargesSlowly() {
        WiredDrops.clear()
        CarPlayAdapter(hooks, chargingLow = { true }).start(usbPlan) { events += it }
        repeat(3) { hooks.host(HostState.FirstFrame); dropsAgain() }
        assertFalse(WiredDrops.repeated())
    }

    @Test fun otherPathsAreNotWatched() {
        adapter.start(wirelessPlan) { events += it }; idle()
        assertEquals(null, hooks.clients)
    }
}

/** DiPlay as the adapter sees it: a host that is up until its teardown completes. */
internal class FakeCarPlayHooks : CarPlayEngineHooks {
    var session = false
    var opened = mutableListOf<Intent?>()
    var selected: Pair<String, String>? = null
    var wireless: Boolean? = null
    var openError: Throwable? = null
    val pendingStops = mutableListOf<() -> Unit>()
    private val statusListeners = mutableListOf<(CarPlayStatus?) -> Unit>()
    private val hostListeners = mutableListOf<(HostState) -> Unit>()

    override fun hasSession() = session
    override fun stopSession(completion: () -> Unit) {
        if (!session) completion() else pendingStops += completion
    }
    fun finishTeardown() {
        session = false
        pendingStops.toList().also { pendingStops.clear() }.forEach { it() }
    }
    override fun addStatusListener(listener: (CarPlayStatus?) -> Unit) { statusListeners += listener }
    override fun removeStatusListener(listener: (CarPlayStatus?) -> Unit) { statusListeners -= listener }
    override fun addHostStateListener(listener: (HostState) -> Unit) { hostListeners += listener }
    override fun removeHostStateListener(listener: (HostState) -> Unit) { hostListeners -= listener }
    override fun selectPhone(address: String, name: String) { selected = address to name }
    override fun setWirelessEnabled(enabled: Boolean) { wireless = enabled }
    override fun openHost(usbAttach: Intent?): Throwable? {
        opened += usbAttach
        if (openError == null) session = true
        return openError
    }
    var wiredStart: (() -> Unit)? = null
    override fun setWiredStartSessionListener(listener: (() -> Unit)?) { wiredStart = listener }
    var milestones: ((WirelessStartupTimeline.Phase) -> Unit)? = null
    override fun setMilestoneListener(listener: ((WirelessStartupTimeline.Phase) -> Unit)?) { milestones = listener }
    fun status(status: CarPlayStatus?) = statusListeners.toList().forEach { it(status) }
    fun host(state: HostState) = hostListeners.toList().forEach { it(state) }
    val listening get() = statusListeners.size + hostListeners.size
    var clients: ((Int, Int) -> Unit)? = null
    override fun watchClients(listener: ((Int, Int) -> Unit)?) { clients = listener }
    var linked = false
    override fun phoneLinked(address: String) = linked
    var wifiHeld = false
    override fun holdWifi(on: Boolean) { wifiHeld = on }
}
