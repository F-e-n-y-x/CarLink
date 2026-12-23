package com.carlink.core.connection

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.os.Looper
import com.carlink.core.core.Engine
import com.carlink.core.core.PhoneKind
import com.carlink.core.detect.AdapterFacts
import com.carlink.core.detect.ExternalBluetoothProbe
import com.carlink.core.detect.KnownPhoneBond
import com.carlink.core.detect.ModulePhone
import com.carlink.core.detect.PortState
import com.carlink.core.detect.StereoBluetooth
import com.carlink.core.detect.StereoBluetoothReport
import com.carlink.core.detect.StereoBluetoothSignal
import com.carlink.core.settings.CarLinkPreferences
import com.carlink.core.settings.WirelessPath
import com.shilapi.xcertplay.transport.ModuleIap2Route
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Which Bluetooth each attempt really goes out on: the session manager, the device's own route decision, what
 * is written for the engine and what is remembered, together (#183). Only the engines and the probe are fake.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class BluetoothTryTest {
    private val app = RuntimeEnvironment.getApplication()
    private val memory get() = BluetoothRouteMemory(app)
    private val preferences = CarLinkPreferences(app)
    private val onModule = "AA:BB:CC:DD:EE:01"
    private val onScreen = "AA:BB:CC:DD:EE:02"
    /** The Bluetooth of each attempt, in order. */
    private val used = mutableListOf<BluetoothRoute?>()

    private inner class FakeAdapter(override val engine: Engine) : EngineAdapter {
        var listener: ((AdapterEvent) -> Unit)? = null
        private var session = false
        override fun start(plan: SessionPlan, listener: (AdapterEvent) -> Unit) { this.listener = listener; session = true }
        override fun stop(onStopped: () -> Unit) { session = false; onStopped() }
        override fun hasSession() = session
        override fun recover(action: RecoveryAction) = true
        fun emit(event: AdapterEvent) { listener!!.invoke(event); idle() }
    }

    /** The phone's link with this screen's own Bluetooth is up. */
    private var linkedHere = false

    private val carPlay = FakeAdapter(Engine.CARPLAY)
    private val androidAuto = FakeAdapter(Engine.ANDROID_AUTO)
    private val device = DeviceEnvironment(app)
    private val environment = object : SessionManager.Environment by device {
        override fun preflight(request: SessionRequest, path: WirelessPath?) = emptyList<Problem>()
        override fun wirelessPaths(request: SessionRequest) = listOf(WirelessPath.WIFI_DIRECT)
        override fun warmUp(request: SessionRequest, done: () -> Unit) = false
        override fun returnHome() {}
        override fun linked(phoneAddress: String) = linkedHere
        override fun refreshServices(phoneAddress: String, done: () -> Unit) = false
    }
    private val manager by lazy {
        SessionManager(mapOf(Engine.CARPLAY to carPlay, Engine.ANDROID_AUTO to androidAuto), environment,
            applySettings = { plan ->
                if (plan.engine == Engine.CARPLAY) DeviceEnvironment.carPlayRoute(app, plan) else DeviceEnvironment.androidAutoRoute(app, plan)
                used += BluetoothRouteMemory.written
            }, worker = { it.run() }, profiles = ConnectionProfiles(), startPerfSession = {})
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun advance(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    @Suppress("DEPRECATION")
    private fun paired(vararg phones: String) =
        BluetoothAdapter.getDefaultAdapter().let { a -> shadowOf(a).setBondedDevices(phones.map(a::getRemoteDevice).toSet()) }

    private fun stereo(vararg signals: StereoBluetoothSignal = arrayOf(StereoBluetoothSignal.MODULE_SERVICE_ANSWERS, StereoBluetoothSignal.MODULE_SETTING),
                       zj: PortState = PortState.NOT_CHECKED) {
        val adapter = AdapterFacts(true, true, true)
        val phones = listOf(KnownPhoneBond(PhoneKind.IPHONE, true))
        ExternalBluetoothProbe.use(StereoBluetoothReport(ExternalBluetoothProbe.classify(signals.toList(), adapter, phones, zj), signals.toList(),
            null, emptyMap(), emptyMap(), PortState.OPEN, emptyList(), adapter, 1, phones, zjSocket = zj))
    }

    private fun connect(phone: String, kind: PhoneKind = PhoneKind.IPHONE) { manager.stop(); idle(); manager.connect(phone, kind, "Phone"); idle() }
    private fun silent(adapter: FakeAdapter = carPlay) = adapter.emit(AdapterEvent.Failed(FailureReason.PHONE_DID_NOT_ANSWER, "silent"))
    private val failed get() = manager.state.value as? SessionState.Failed
    private val phase get() = (manager.state.value as SessionState.Active).phase

    @Before fun setUp() {
        stereo()
        paired(onModule, onScreen)
        preferences.wirelessOnExternalBluetooth = true
    }

    @After fun tearDown() {
        ExternalBluetoothProbe.reset()
        BluetoothRouteMemory.trying = null
        BluetoothRouteMemory.written = null
        ModuleIap2Route.lastPhone = null
        ModulePhone.current = null
    }

    // --- There and back ---

    @Test fun anUnansweredPhoneIsTriedOverTheModuleAndThenStaysThere() {
        connect(onModule); silent()
        assertEquals(listOf(BluetoothRoute.OWN, BluetoothRoute.MODULE), used)
        ModuleIap2Route.lastPhone = onModule to "Phone"
        carPlay.emit(AdapterEvent.Progress(3, 6, ProgressStage.JOINING_WIFI))
        assertEquals("nothing is remembered before it is connected", null, memory.last(Engine.CARPLAY))
        carPlay.emit(AdapterEvent.Connected)
        assertEquals(BluetoothRoute.MODULE, memory.last(Engine.CARPLAY))
        assertEquals("the try is over once it is recorded", null, BluetoothRouteMemory.trying)
        used.clear()
        connect(onModule)
        assertEquals(listOf(BluetoothRoute.MODULE), used)
    }

    @Test fun twoPhonesEachKeepTheirOwnBluetooth() {
        memory.remember(Engine.CARPLAY, BluetoothRoute.OWN, onScreen)
        memory.remember(Engine.CARPLAY, BluetoothRoute.MODULE, onModule)
        connect(onScreen); connect(onModule); connect(onScreen)
        assertEquals(listOf(BluetoothRoute.OWN, BluetoothRoute.MODULE, BluetoothRoute.OWN), used)
    }

    @Test fun aPhoneThatLeftTheModuleGetsThisScreensBluetoothOnceAndKeepsIt() {
        memory.remember(Engine.CARPLAY, BluetoothRoute.MODULE, onModule)
        connect(onModule); silent()
        assertEquals(listOf(BluetoothRoute.MODULE, BluetoothRoute.OWN), used)
        carPlay.emit(AdapterEvent.Connected)
        used.clear()
        connect(onModule)
        assertEquals(listOf(BluetoothRoute.OWN), used)
    }

    @Test fun aPhoneNotSeenBeforeStartsOnTheLastBluetoothAndIsTriedOnTheOther() {
        memory.remember(Engine.CARPLAY, BluetoothRoute.MODULE, onModule)
        connect(onScreen); silent()
        assertEquals(listOf(BluetoothRoute.MODULE, BluetoothRoute.OWN), used)
        silent()
        assertEquals("one change, then it stops", 2, used.size)
        assertEquals(FailureReason.PHONE_DID_NOT_ANSWER, failed?.reason)
        assertEquals("nothing connected, nothing learnt", BluetoothRoute.MODULE, memory.last(Engine.CARPLAY))
    }

    @Test fun aModuleThatCannotBeReachedGivesWayToThisScreensBluetooth() {
        memory.remember(Engine.CARPLAY, BluetoothRoute.MODULE, onModule)
        connect(onModule)
        carPlay.emit(AdapterEvent.Failed(FailureReason.EXTERNAL_MODULE, "no daemon"))
        assertEquals(listOf(BluetoothRoute.MODULE, BluetoothRoute.OWN), used)
        silent()
        assertEquals("what failed first", FailureReason.EXTERNAL_MODULE, failed?.reason)
    }

    @Test fun thisScreensBluetoothIsNotTriedForAPhoneItIsNotPairedWith() {
        paired(onScreen)
        memory.remember(Engine.CARPLAY, BluetoothRoute.MODULE, onModule)
        connect(onModule); silent()
        assertEquals(listOf(BluetoothRoute.MODULE), used)
    }

    @Test fun theDriversChoiceIsNeverLeft() {
        preferences.useStereoBluetooth = true
        memory.remember(Engine.CARPLAY, BluetoothRoute.MODULE, onModule)
        connect(onModule); silent()
        preferences.useStereoBluetooth = false; preferences.useAndroidBluetooth = true
        connect(onModule); silent()
        assertEquals(listOf(BluetoothRoute.MODULE, BluetoothRoute.OWN), used)
    }

    @Test fun aPhoneThisScreenReachedGoesToTheModuleOnlyOnceItIsUnpairedHere() {
        memory.remember(Engine.CARPLAY, BluetoothRoute.OWN, onModule)
        connect(onModule); silent()
        assertEquals("away or switched off: no second wait", listOf(BluetoothRoute.OWN), used)
        used.clear(); paired(onScreen)
        connect(onModule); silent()
        assertEquals(listOf(BluetoothRoute.OWN, BluetoothRoute.MODULE), used)
    }

    @Test fun anOpenPortAloneIsNeverTried() {
        stereo(StereoBluetoothSignal.MODULE_SERVICE_ANSWERS)
        connect(onModule); silent()
        assertEquals(listOf(BluetoothRoute.OWN), used)
    }

    // --- The module switch ---

    @Test fun aModuleSwitchedOffIsNotRemembered() {
        preferences.wirelessOnExternalBluetooth = false
        for (engine in Engine.entries) memory.remember(engine, BluetoothRoute.MODULE, onModule)
        connect(onModule)
        assertEquals("CarPlay needs the switch even with the ZLink daemon", listOf(BluetoothRoute.OWN), used)
        used.clear()
        connect(onModule, PhoneKind.ANDROID)
        assertEquals("the daemon carries Android Auto by itself", listOf(BluetoothRoute.MODULE), used)
        used.clear()
        stereo(StereoBluetoothSignal.MODULE_SETTING, zj = PortState.OPEN)
        connect(onModule, PhoneKind.ANDROID); connect(onModule)
        stereo(StereoBluetoothSignal.FYT_SETTING)
        connect(onModule, PhoneKind.ANDROID); connect(onModule)
        assertEquals(List(4) { BluetoothRoute.OWN }, used)
    }

    // --- The try's time ---

    @Test fun theModuleTryHasOneDeadline() {
        connect(onModule); silent()
        carPlay.emit(AdapterEvent.Progress(1, 6, ProgressStage.WAITING_FOR_PHONE))
        advance(25_000)
        assertTrue("a cold page took 25 s", manager.state.value is SessionState.Active)
        carPlay.emit(AdapterEvent.Stalled(FailureReason.PHONE_DID_NOT_ANSWER, "still nothing"))
        advance(6_000)
        assertEquals("a restart does not begin the wait again", FailureReason.PHONE_DID_NOT_ANSWER, failed?.reason)
    }

    @Test fun aPhoneThatAnsweredTheTryIsNotCutOff() {
        connect(onModule); silent()
        carPlay.emit(AdapterEvent.Progress(2, 6, ProgressStage.HANDSHAKE))
        carPlay.emit(AdapterEvent.Progress(3, 6, ProgressStage.JOINING_WIFI))
        advance(5_000)
        carPlay.emit(AdapterEvent.Progress(5, 6, ProgressStage.STARTING_PROJECTION))
        advance(10_000)
        carPlay.emit(AdapterEvent.Progress(5, 6, ProgressStage.STARTING_PROJECTION))
        assertTrue(manager.state.value is SessionState.Active)
        assertEquals(2, used.size)
    }

    // --- The phone turns up on this screen's Bluetooth ---

    @Test fun aPhoneThatArrivesOnThisScreenEndsTheUnansweredTry() {
        linkedHere = true
        connect(onModule); silent()
        manager.onBluetoothPhone(onScreen, PhoneKind.IPHONE, "Another"); advance(SessionManager.LINK_HOLDS_MILLIS)
        assertEquals("another phone does not", 2, used.size)
        manager.onBluetoothPhone(onModule.lowercase(), PhoneKind.IPHONE, "Phone"); advance(SessionManager.LINK_HOLDS_MILLIS)
        assertEquals(listOf(BluetoothRoute.OWN, BluetoothRoute.MODULE, BluetoothRoute.OWN), used)
        manager.onBluetoothPhone(onModule, PhoneKind.IPHONE, "Phone"); advance(SessionManager.LINK_HOLDS_MILLIS)
        silent()
        assertEquals("no second try in this request", 3, used.size)
        assertTrue(failed != null)
    }

    @Test fun aTryThePhoneAnsweredGoesOn() {
        connect(onModule); silent()
        linkedHere = true
        manager.onBluetoothPhone(onModule, PhoneKind.IPHONE, "Phone"); idle()
        carPlay.emit(AdapterEvent.Progress(2, 6, ProgressStage.HANDSHAKE)) // answers while the link is being checked
        advance(SessionManager.LINK_HOLDS_MILLIS)
        assertEquals(2, used.size)
    }

    /** Our own first attempt can bring a link up for a moment, and it is reported up to 12 s late. */
    @Test fun aLinkThatIsGoneAgainDoesNotEndTheTry() {
        connect(onModule); silent()
        manager.onBluetoothPhone(onModule, PhoneKind.IPHONE, "Phone"); advance(SessionManager.LINK_HOLDS_MILLIS)
        assertEquals(listOf(BluetoothRoute.OWN, BluetoothRoute.MODULE), used)
    }

    // --- After the try ---

    @Test fun aLaterModuleFailureIsShownAsItIs() {
        connect(onModule); silent()
        carPlay.emit(AdapterEvent.Connected)
        carPlay.emit(AdapterEvent.Failed(FailureReason.EXTERNAL_MODULE, "the daemon went away"))
        assertEquals(FailureReason.EXTERNAL_MODULE, failed?.reason)
    }

    @Test fun disconnectDuringTheTryEndsIt() {
        connect(onModule); silent()
        assertEquals(Engine.CARPLAY to BluetoothRoute.MODULE, BluetoothRouteMemory.trying)
        manager.disconnect(); idle()
        assertEquals(SessionState.Idle, manager.state.value)
        assertEquals(null, BluetoothRouteMemory.trying)
        advance(120_000)
        assertEquals("nothing goes on", 2, used.size)
        assertEquals("nothing is remembered", null, memory.last(Engine.CARPLAY))
        used.clear()
        connect(onModule)
        assertEquals(listOf(BluetoothRoute.OWN), used)
    }

    // --- Whose route it was ---

    @Test fun onlyAConfirmedPhoneIsRemembered() {
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.MODULE, null)
        ModulePhone.current = "MODULE:PIXEL 9" to "Pixel 9"
        connect(onScreen, PhoneKind.ANDROID)
        androidAuto.emit(AdapterEvent.Connected)
        assertEquals("another phone may have answered", null, memory.of(onScreen))
        assertEquals("the module's own name for it", BluetoothRoute.MODULE, memory.of("MODULE:PIXEL 9"))
    }

    @Test fun aReportFromAnEarlierSessionIsNotThisPhone() {
        stereo(StereoBluetoothSignal.MODULE_SETTING, zj = PortState.OPEN) // the ZJ module never reports an address
        ModuleIap2Route.lastPhone = onScreen to "Earlier"
        memory.remember(Engine.CARPLAY, BluetoothRoute.MODULE, null)
        connect(onModule)
        carPlay.emit(AdapterEvent.Connected)
        assertEquals(null, memory.of(onScreen))
        assertEquals(null, memory.of(onModule))
        assertEquals(BluetoothRoute.MODULE, memory.last(Engine.CARPLAY))
    }

    /** Android Auto takes any phone that calls back: only one linked with this screen is certain. */
    @Test fun anAndroidPhoneIsThisScreensOnlyWhenItIsLinkedHere() {
        connect(onScreen, PhoneKind.ANDROID)
        androidAuto.emit(AdapterEvent.Connected)
        assertEquals(null, memory.of(onScreen))
        assertEquals(BluetoothRoute.OWN, memory.last(Engine.ANDROID_AUTO))
        @Suppress("DEPRECATION")
        shadowOf(BluetoothAdapter.getDefaultAdapter().getRemoteDevice(onScreen)).setConnected(true)
        connect(onScreen, PhoneKind.ANDROID)
        androidAuto.emit(AdapterEvent.Connected)
        assertEquals(BluetoothRoute.OWN, memory.of(onScreen))
    }

    // --- Home's candidates ---

    @Test fun onlyTheEngineOnTheModuleListsPhonesNotPairedHere() { // #18
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.MODULE, null)
        assertTrue(DeviceEnvironment.moduleCarriesBluetooth(app, Engine.ANDROID_AUTO))
        assertFalse(DeviceEnvironment.moduleCarriesBluetooth(app, Engine.CARPLAY))
        assertFalse(DeviceEnvironment.mayStartFromHome(app, "AA:BB:CC:DD:EE:09", PhoneKind.IPHONE, paired = false))
        assertTrue(DeviceEnvironment.mayStartFromHome(app, "AA:BB:CC:DD:EE:09", PhoneKind.IPHONE, paired = true))
        assertTrue(DeviceEnvironment.mayStartFromHome(app, "AA:BB:CC:DD:EE:08", PhoneKind.ANDROID, paired = false))
        memory.remember(Engine.CARPLAY, BluetoothRoute.MODULE, onModule)
        assertTrue(DeviceEnvironment.mayStartFromHome(app, onModule, PhoneKind.IPHONE, paired = false))
    }

    @Test fun choosingTheBluetoothOnTheFailureConnectsAgain() {
        memory.remember(Engine.CARPLAY, BluetoothRoute.MODULE, onModule)
        paired()
        connect(onModule); silent()
        assertTrue(failed != null)
        preferences.useAndroidBluetooth = true
        manager.onBluetoothChosen(); idle()
        assertEquals(listOf(BluetoothRoute.MODULE, BluetoothRoute.OWN), used)
    }
}
