package com.carlink.core.connection

import android.app.Application
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Looper
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkNoticeKind
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.KindEvidence
import com.carlink.core.settings.WirelessPath
import com.shilapi.xcertplay.CarPlayHostIntegration.HostState
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * [SessionManager] with fake engines. The USB/Bluetooth rules each broke on the driver's head
 * unit once (v1 EngineCoordinatorTest); the path and stop-completion rules come from the engine
 * dissections (design/REBUILD_V2.md).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class SessionManagerTest {
    private val log = mutableListOf<String>()
    private val applied = mutableListOf<SessionPlan>()
    private val remembered = mutableListOf<Pair<String, WirelessPath>>()
    private val rememberedKinds = mutableListOf<Pair<String, PhoneKind?>>()
    private var problems: (SessionRequest, WirelessPath?) -> List<Problem> = { _, _ -> emptyList() }
    private var paths = listOf(WirelessPath.WIFI_DIRECT, WirelessPath.CAR_HOTSPOT)
    private var usbPresent = false
    private val engaged = mutableListOf<Engine?>()
    private val connectedEngines = mutableListOf<Engine>()

    private inner class FakeAdapter(override val engine: Engine) : EngineAdapter {
        var listener: ((AdapterEvent) -> Unit)? = null
        var plan: SessionPlan? = null
        var session = false
        /** When false, stop completions are held until [completeStop]. */
        var stopsAtOnce = true
        private val pendingStops = mutableListOf<() -> Unit>()

        override fun start(plan: SessionPlan, listener: (AdapterEvent) -> Unit) {
            check(!session) { "started while a session still runs" }
            log += "$engine start ${plan.transport} ${plan.path}"
            this.plan = plan
            this.listener = listener
            session = true
        }

        override fun stop(onStopped: () -> Unit) = stop(false, onStopped)

        override fun stop(keepWirelessNetwork: Boolean, onStopped: () -> Unit) {
            log += "$engine stop" + if (keepWirelessNetwork) " keep" else ""
            kept = false
            if (stopsAtOnce) { session = false; onStopped() } else pendingStops += { session = false; onStopped() }
        }

        /** A group kept after a driver stop (Android Auto's grace). */
        var kept = false
        override fun stopForDriver(onStopped: () -> Unit) { log += "$engine stop driver"; kept = true; session = false; onStopped() }
        override fun hasKeptGroup(phoneAddress: String?) = kept
        override fun hasSession() = session

        /** A start-up report found the engine's process alive but idle (e.g. prewarmed). */
        var orphanIdle = false
        /** The engine found at start-up still shows a picture (the main process was killed under it). */
        var orphanProjecting = false
        /** The kept session's picture ended while its service still stops. */
        var keptPictureGone = false
        override fun keptSessionProjects() = session && !keptPictureGone
        override fun whenOrphanKnown(decide: (projecting: Boolean) -> Unit) {
            if (orphanIdle) session = false
            decide(orphanProjecting)
        }

        val recovered = mutableListOf<RecoveryAction>()
        var recoverWorks = true
        override fun recover(action: RecoveryAction): Boolean { recovered += action; return recoverWorks }

        fun completeStop() { pendingStops.toList().forEach { it() }; pendingStops.clear() }

        fun emit(event: AdapterEvent) = listener!!.invoke(event)
    }

    private val carPlay = FakeAdapter(Engine.CARPLAY)
    private val androidAuto = FakeAdapter(Engine.ANDROID_AUTO)

    private val env = object : SessionManager.Environment {
        override var autoConnectUsb = true
        override var autoConnectBluetooth = true
        override var autoConnectPaused = false
        /** Blocks wireless for both engines; [blockedFor] decides per engine when set. */
        var wirelessUnavailable = false
        var blockedFor: ((Engine) -> Boolean)? = null
        override fun wirelessUnavailable(engine: Engine, phoneAddress: String?) = blockedFor?.invoke(engine) ?: wirelessUnavailable
        var stereoChanged: (() -> Unit)? = null
        override fun recheckStereo(engine: Engine, changed: () -> Unit) { stereoChanged = changed }
        /** The network watch while one is registered; [networkWatches] counts registrations. */
        var networkChanged: (() -> Unit)? = null
        var networkWatches = 0
        override fun watchNetworks(changed: () -> Unit): () -> Unit {
            networkWatches++
            networkChanged = changed
            return { networkChanged = null }
        }
        override fun preflight(request: SessionRequest, path: WirelessPath?) = problems(request, path)
        /** CarPlay's Same Wi-Fi over Ethernet (#87): the session does not use the Wi-Fi client. */
        var sameWifiWired = false
        override fun needsWifiClient(request: SessionRequest, path: WirelessPath?) =
            DevicePreflight.needsWifiClient(request, path, sameWifiWired)
        override fun wirelessPaths(request: SessionRequest) = paths
        var noPictures = 0
        override fun carPlayPictureNeverCame() { noPictures++ }
        override fun rememberWorkingPath(engine: Engine, phoneAddress: String, path: WirelessPath, once: Boolean) {
            if (once) rememberedOnce += phoneAddress to path else remembered += phoneAddress to path
        }
        override fun rememberPhone(phoneAddress: String, kind: PhoneKind?, name: String?) { rememberedKinds += phoneAddress to kind }
        var connected: List<PhoneOption> = emptyList()
        var moduleWait: Long? = null
        var modulePhone: Pair<String, String?>? = null
        override fun modulePhone(engine: Engine) = modulePhone
        /** The sessions that connected over Bluetooth. */
        val reached = mutableListOf<Pair<Engine, String?>>()
        override fun onReachedOverBluetooth(engine: Engine, phoneAddress: String?) { reached += engine to phoneAddress }
        var ownHotspot: String? = null
        override fun possibleOwnHotspot(request: SessionRequest) = ownHotspot
        var moduleWorthTrying = false
        var tryingModule = false
        var moduleTries = 0
        override fun tryOtherBluetooth(engine: Engine, phoneAddress: String?) =
            if (moduleWorthTrying) BluetoothRoute.MODULE.also { moduleTries++; tryingModule = true } else null
        override fun endBluetoothTry() { tryingModule = false }
        var serials: (Intent?) -> String? = { null }
        override fun usbSerial(attach: Intent?) = serials(attach)
        override fun modulePhoneWaitMillis(request: SessionRequest) = moduleWait
        override fun connectedPhones() = connected
        override fun usbPhonePresent(engine: Engine) = usbPresent
        override fun onEngaged(engine: Engine?) { engaged += engine; if (engine == null) audio += "release" }
        override fun onConnected(engine: Engine) { connectedEngines += engine; audio += "connected" }
        var nothingKept = 0
        override fun onNoProjectionLeft() { nothingKept++ }
        /** What the stereo's audio source would see: connected (claim), release (disengaged) or pause (kept). */
        val audio = mutableListOf<String>()
        override fun onRecoveryPause(engine: Engine) { audio += "pause"; engaged += null }
        override fun returnHome() { log += "home" }
        var wrong: (Engine) -> KindEvidence.WrongType? = { null }
        override fun wrongType(phoneAddress: String, engine: Engine) = wrong(engine)
        var servicesRead: (() -> Unit)? = null
        var linkedNow = false
        override fun linked(phoneAddress: String) = linkedNow
        var readsServices = true
        override fun refreshServices(phoneAddress: String, done: () -> Unit): Boolean { servicesRead = done; return readsServices }
        var screenIsOn = true
        override fun screenOn() = screenIsOn
        override fun log(message: String) { notes += message }
        var warmUps = 0
        var warmUpDone: (() -> Unit)? = null
        var warmUpAvailable = false
        var hotspotTries = 0
        var hotspotDone: ((Boolean) -> Unit)? = null
        var hotspotAvailable = false
        var newStarts = 0
        override fun onNewStart() { newStarts++ }
        override fun turnOnCarHotspot(done: (Boolean) -> Unit): Boolean {
            if (!hotspotAvailable) return false
            hotspotTries++
            hotspotDone = done
            return true
        }
        override fun warmUp(request: SessionRequest, done: () -> Unit): Boolean {
            if (!warmUpAvailable) return false
            warmUps++
            warmUpDone = done
            return true
        }
    }
    private val notes = mutableListOf<String>()
    private var profiles = ConnectionProfiles()

    private var perfDecisions = 0
    private var applyFails: Exception? = null
    private var applyFailures = Int.MAX_VALUE
    private fun manager() = SessionManager(
        mapOf(Engine.CARPLAY to carPlay, Engine.ANDROID_AUTO to androidAuto), env,
        applySettings = { applied += it; applyFails?.let { e -> if (applyFailures-- > 0) throw e } }, worker = { it.run() }, profiles = profiles,
        startPerfSession = { perfDecisions++ }, elapsed = { android.os.SystemClock.uptimeMillis() + sleptMillis },
    )

    private val rememberedOnce = mutableListOf<Pair<String, WirelessPath>>()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun advance(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
    private val starts get() = log.filter { "start" in it }

    // --- The try records for the shared log's summary ------------------------------------------

    private val tries get() = notes.mapNotNull(TryRecord::parse)
    /** Deep sleep so far: real time passes, the uptime clock stands still. */
    private var sleptMillis = 0L

    @Test fun aRecordCountsTheTimeTheStereoSlept() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        advance(2_000)
        carPlay.emit(AdapterEvent.Connected); idle()
        advance(60_000); sleptMillis += 3_600_000
        m.disconnect(); idle()
        assertEquals(3_662_000, tries.single().millis)
        assertEquals(2_000L, tries.single().pictureMillis)
    }

    @Test fun theTimeToThePictureStartsWhenTheScreenCanOpen() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.HostDeferred(true)); idle()
        advance(40_000)
        carPlay.emit(AdapterEvent.HostDeferred(false)); idle()
        advance(5_000)
        carPlay.emit(AdapterEvent.Connected); idle()
        advance(10_000)
        m.disconnect(); idle()
        assertEquals(5_000L, tries.single().pictureMillis)
        assertEquals(15_000, tries.single().millis)
    }

    @Test fun aNetworkNameInAFailureReachesNoLine() {
        paths = listOf(WirelessPath.CAR_HOTSPOT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.WIFI_SETUP_FAILED, "Could not establish MANUAL hotspot: Manual hotspot SSID does not match " +
            "the active local AP configuration: 'A rather long made-up network name'")); idle()
        assertTrue(notes.none { "made-up" in it || "rather" in it })
        assertEquals("Could not establish MANUAL hotspot: Manual hotspot SSID does not match the active local AP configuration: '[name]'", tries.single().detail)
    }

    @Test fun everyFinishedTryLeavesOneRecordWithItsFurthestStep() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Progress(2, 4, ProgressStage.JOINING_WIFI)); idle()
        advance(3_000)
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_NEVER_REACHED_CAR, "no TCP")); idle() // the next path starts
        carPlay.emit(AdapterEvent.Failed(FailureReason.BLUETOOTH, "no answer")); idle()
        assertEquals(listOf(TryResult.RETRIED, TryResult.FAILED), tries.map { it.result })
        val (first, second) = tries
        assertEquals("WIFI_DIRECT", first.where)
        assertEquals(ProgressStage.JOINING_WIFI, first.stage)
        assertEquals(3_000, first.millis)
        assertEquals(null, first.pictureMillis)
        assertEquals(FailureReason.PHONE_NEVER_REACHED_CAR to "no TCP", first.reason to first.detail)
        assertEquals("CAR_HOTSPOT", second.where)
        assertEquals(ProgressStage.WAITING_FOR_PHONE, second.stage)
    }

    @Test fun aRecordSaysWhoEndedAWorkingSession() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        fun session(end: () -> Unit) {
            m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
            advance(2_000)
            carPlay.emit(AdapterEvent.Connected); idle()
            advance(60_000)
            end(); idle()
        }
        session { m.disconnect() }
        session { carPlay.emit(AdapterEvent.Ended(byUser = false)) }
        session { carPlay.emit(AdapterEvent.Ended(byUser = true)) }
        session { m.connect("CC:DD", PhoneKind.ANDROID, "Pixel") }
        assertEquals(listOf(TryResult.DRIVER, TryResult.PHONE_LEFT, TryResult.DRIVER, TryResult.STOPPED), tries.map { it.result })
        assertTrue(tries.all { it.pictureMillis == 2_000L && it.millis == 62_000L })
        // Tagged with its own session, not with the one that replaced it.
        assertTrue(notes.last { it.startsWith("try ") }.endsWith("#s4"))
    }

    @Test fun anUnpluggedPhoneIsRecordedAsUnplugged() {
        val m = manager()
        projectingWiredIphone(m)
        usbPresent = false; m.onUsbDetached()
        advance(SessionManager.USB_GONE_CONNECTED_GRACE_MILLIS)
        assertEquals(TryResult.UNPLUGGED, tries.single().result)
        assertEquals("USB", tries.single().where)
    }

    // --- Basic flow ---------------------------------------------------------------------------

    @Test fun theExperimentArmIsDecidedOncePerConnectionRequest() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals(1, perfDecisions)
        androidAuto.emit(AdapterEvent.Connected); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, "stream timeout")); idle()
        advance(10_000)
        assertEquals("a recovery of the same request keeps the arm", 1, perfDecisions)
        m.retry(); idle()
        assertEquals("a new request decides again", 2, perfDecisions)
    }

    /** #126: the stereo's audio source is claimed at the picture, not when a session that may be refused starts. */
    @Test fun onlyASessionThatReachedItsPictureIsReportedConnected() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(Engine.CARPLAY, engaged.last())
        carPlay.emit(AdapterEvent.Failed(FailureReason.EXTERNAL_MODULE, "com.syu.carlink reads the same port")); idle()
        assertTrue("refused before connecting", connectedEngines.isEmpty())
        assertEquals(null, engaged.last())
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        assertEquals(listOf(Engine.CARPLAY), connectedEngines)
        m.disconnect(); idle()
        assertEquals("the end path still disengages, which releases it", null, engaged.last())
    }

    @Test fun anAndroidPhoneTheModuleNeverNamedIsSavedAndShownByItsOwnReport() { // #97
        paths = listOf(WirelessPath.WIFI_DIRECT)
        env.modulePhone = "MODULE:XIAOMI 1" to "Xiaomi 13T Pro"
        val m = manager()
        m.connect(null, PhoneKind.ANDROID, null); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        assertTrue(("MODULE:XIAOMI 1" to PhoneKind.ANDROID) in rememberedKinds)
        assertTrue("listed as a wireless phone", ("MODULE:XIAOMI 1" to WirelessPath.WIFI_DIRECT) in remembered)
        assertEquals("Xiaomi 13T Pro", (m.state.value as SessionState.Active).request.phoneName)
    }

    /** The module connects whichever phone is there: the phone list marks the running phone by its address. */
    @Test fun anotherModulePhoneThanTheOneAskedForIsShownAsTheSessionsPhone() { // #97
        paths = listOf(WirelessPath.WIFI_DIRECT)
        env.modulePhone = "MODULE:XIAOMI 1" to "Xiaomi 13T Pro"
        val m = manager()
        m.connect("MODULE:PIXEL 8", PhoneKind.ANDROID, "Pixel 8"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        val request = (m.state.value as SessionState.Active).request
        assertEquals("MODULE:XIAOMI 1", request.phoneAddress)
        assertEquals("Xiaomi 13T Pro", request.phoneName)
    }

    @Test fun aReconnectKeepsTheNameOfTheAndroidPhoneThatAnswered() { // #97
        paths = listOf(WirelessPath.WIFI_DIRECT)
        env.modulePhone = "MODULE:XIAOMI 1" to "Xiaomi 13T Pro"
        val m = manager()
        m.connect(null, PhoneKind.ANDROID, null); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        val connected = (m.state.value as SessionState.Active).request
        androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, "stream timeout")); idle()
        advance(10_000)
        assertEquals(2, starts.size)
        // The floating panel shows "reconnecting" only for the request that was connected.
        assertEquals(connected, (m.state.value as SessionState.Active).request)
        // The next connection starts without it.
        env.modulePhone = null
        m.disconnect(); idle()
        m.connect(null, PhoneKind.ANDROID, null); idle()
        assertEquals(null, (m.state.value as SessionState.Active).request.phoneName)
    }

    @Test fun androidAutosProcessDyingAfterAPictureReconnectsWithoutATap() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.ENGINE_STOPPED, "the Android Auto process stopped")); idle()
        assertTrue("${m.state.value}", m.state.value is SessionState.Active)
        assertEquals("the dead process's Wi-Fi Direct group is not reused", "ANDROID_AUTO stop", log.last())
        advance(10_000)
        assertEquals(2, starts.size)
    }

    @Test fun androidAutosProcessDyingBeforeAnyPictureIsAFailure() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.ENGINE_STOPPED, "the Android Auto process stopped")); idle()
        assertTrue("${m.state.value}", m.state.value is SessionState.Failed)
    }

    @Test fun theEnginesOwnRefusalAfterAPictureStillStops() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.ENGINE, "wireless is paused by the engine's boot-loop guard")); idle()
        assertTrue("${m.state.value}", m.state.value is SessionState.Failed)
    }

    @Test fun anEngineThatDoesNotTakeItsSettingsIsAFailureWithAReason() {
        applyFails = com.carlink.core.engine.EngineSettingsException("Android Auto did not take its settings")
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        val failed = m.state.value as? SessionState.Failed
        assertEquals("${m.state.value}", FailureReason.ENGINE_STOPPED, failed?.reason)
        assertEquals("Android Auto did not take its settings", failed?.detail)
        assertTrue("not started with the last session's settings", starts.isEmpty())
        assertEquals("asked once more by itself", 2, applied.size)
        assertEquals(1, tries.size)
        applyFails = null
        m.retry(); idle()
        assertEquals("Try again works", 1, starts.size)
    }

    /** After boot a slow stereo can need longer than the deadline to start ":aa": that start connects late, as it always did. */
    @Test fun anEngineThatIsSlowOnceStillStartsWithoutATap() {
        applyFails = com.carlink.core.engine.EngineSettingsException("Android Auto did not take its settings")
        applyFailures = 1
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertTrue("${m.state.value}", m.state.value is SessionState.Active)
        assertEquals(1, starts.size)
        assertEquals(2, applied.size)
    }

    /** Each crash after a stable minute gives the ordinary budget back; the crashes of one request have their own end. */
    @Test fun anEngineThatKeepsDyingAfterAStablePictureIsGivenUp() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        fun crashAfterAMinute() {
            androidAuto.emit(AdapterEvent.Connected); idle()
            advance(61_000)
            androidAuto.emit(AdapterEvent.Failed(FailureReason.ENGINE_STOPPED, "the Android Auto process stopped")); idle()
        }
        repeat(6) { n ->
            crashAfterAMinute()
            assertTrue("crash ${n + 1}: ${m.state.value}", m.state.value is SessionState.Active)
            advance(10_000)
            assertEquals(n + 2, starts.size)
        }
        crashAfterAMinute()
        assertTrue("${m.state.value}", m.state.value is SessionState.Failed)
        m.onBluetoothPhone("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals("its Bluetooth coming back does not start the loop again", 7, starts.size)
        m.retry(); idle()
        crashAfterAMinute()
        assertTrue("Try again counts from the start", m.state.value is SessionState.Active)
    }

    @Test fun anEngineThatDoesNotTakeItsSettingsWhileDrivingIsTriedAgain() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        applyFails = com.carlink.core.engine.EngineSettingsException("Android Auto did not take its settings")
        androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, null)); idle()
        advance(10_000)
        assertTrue("${m.state.value}", m.state.value is SessionState.Active)
        assertEquals(1, starts.size)
        applyFails = null
        advance(10_000)
        assertEquals(2, starts.size)
    }

    /** Anything else that goes wrong before the engine's settings are written never stopped a start, and still does not. */
    @Test fun anotherErrorWhileApplyingSettingsStillStarts() {
        applyFails = IllegalStateException("could not read the decoders")
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(1, starts.size)
    }

    @Test fun wirelessRecoveryRetriesFourTimesThenOffersTryAgain() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        for (delay in listOf(10_000L, 10_000L, 10_000L, 10_000L)) {
            val before = starts.size
            androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, "stream timeout")); idle()
            assertTrue(m.state.value is SessionState.Active)
            advance(delay - 1)
            assertEquals(before, starts.size)
            advance(1)
            assertEquals(before + 1, starts.size)
        }
        assertTrue(log.any { it == "ANDROID_AUTO stop keep" })
        assertTrue(notes.any { "wireless recovery in 10s" in it })
        androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, null)); idle()
        assertTrue(m.state.value is SessionState.Failed)
        advance(30_000) // inside the quiet minute
        assertEquals(5, starts.size)
        m.onBluetoothPhone("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals("a repeated Bluetooth event must not reset the budget", 5, starts.size)
        m.retry(); idle()
        assertEquals(6, starts.size)
    }

    @Test fun recoveryWaitsForTeardownAndIgnoresOldEvents() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        androidAuto.stopsAtOnce = false
        val oldListener = androidAuto.listener!!
        androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, null)); idle()
        oldListener(AdapterEvent.Ended(true)); idle()
        advance(10_000)
        assertEquals(1, starts.size)
        androidAuto.completeStop(); idle()
        assertEquals(2, starts.size)
        m.disconnect(); idle()
        advance(60_000)
        androidAuto.completeStop(); idle()
        assertEquals(2, starts.size)
        assertEquals(SessionState.Idle, m.state.value)
    }

    @Test fun disconnectDuringRecoveryCancelsTheScheduledStart() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, null)); idle()
        m.disconnect(); idle()
        advance(60_000)
        assertEquals(1, starts.size)
        assertTrue(env.autoConnectPaused)
        assertEquals(SessionState.Idle, m.state.value)
        assertTrue("Disconnect releases the preserved group", log.last { "stop" in it } == "ANDROID_AUTO stop")
    }

    @Test fun recoveryRechecksRadioPermissionsBeforeStarting() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, null)); idle()
        problems = { _, _ -> listOf(Problem.WIFI_OFF) }
        advance(10_000)
        assertEquals(1, starts.size)
        assertEquals(listOf(Problem.WIFI_OFF), (m.state.value as SessionState.Blocked).problems)
    }

    @Test fun aStableProjectionResetsAnExhaustedRecoveryBudget() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        repeat(4) {
            androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, null)); idle()
            advance(10_000)
        }
        androidAuto.emit(AdapterEvent.Connected); idle()
        advance(60_000)
        androidAuto.emit(AdapterEvent.Retrying(1, FailureReason.LINK_TOO_WEAK)); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, null)); idle()
        advance(10_000)
        assertEquals(6, starts.size)
    }

    @Test fun noEndlessRetryBeforeTheFirstPictureOrAfterExplicitEnd() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, null)); idle()
        advance(60_000)
        assertTrue(m.state.value is SessionState.Failed)
        assertEquals(1, starts.size)
        m.retry(); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        androidAuto.emit(AdapterEvent.Ended(false)); idle()
        advance(60_000)
        assertEquals(2, starts.size)
        assertEquals(SessionState.Idle, m.state.value)
    }

    @Test fun switchingPhoneDuringCooldownDoesNotRestartTheOldPhone() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, null)); idle()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        advance(60_000)
        assertEquals(2, starts.size)
        assertEquals(Engine.CARPLAY, m.state.value.engine)
    }

    @Test fun connectWritesSettingsThenStartsOnTheFirstPath() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel")
        idle()
        assertEquals(listOf("ANDROID_AUTO start WIRELESS WIFI_DIRECT"), starts)
        assertEquals(WirelessPath.WIFI_DIRECT, applied.single().path)
        assertEquals(Engine.ANDROID_AUTO, engaged.last())
        androidAuto.emit(AdapterEvent.Connected); idle()
        assertEquals(SessionState.Phase.Connected, (m.state.value as SessionState.Active).phase)
        assertEquals(listOf("AA:BB" to WirelessPath.WIFI_DIRECT), remembered)
    }

    @Test fun aTapDoesNotSaveTheListedTypeButAConnectionDoes() { // module stereo, 2026-11-08
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Car phone"); idle()
        assertEquals(listOf<Pair<String, PhoneKind?>>("AA:BB" to null), rememberedKinds)
        androidAuto.emit(AdapterEvent.Connected); idle()
        assertEquals("AA:BB" to PhoneKind.ANDROID, rememberedKinds.last())
    }

    @Test fun anIdleEngineProcessFoundAtStartUpIsNotStopped() { // 2026-11-10: prewarmed ":aa"
        androidAuto.session = true
        androidAuto.orphanIdle = true
        manager(); idle()
        assertTrue(log.none { "stop" in it })
        assertTrue(notes.none { "orphaned" in it })
    }

    /** #126: a claim the previous process left is released at start-up, never under a kept projection. */
    @Test fun startUpReportsWhenNoProjectionWasKept() {
        manager(); idle()
        assertEquals("nothing ran", 1, env.nothingKept)
    }

    @Test fun startUpReportsNothingKeptAfterStoppingAnOrphan() {
        androidAuto.session = true
        manager(); idle()
        assertTrue(notes.any { "orphaned" in it })
        assertEquals(1, env.nothingKept)
    }

    @Test fun startUpDoesNotReportNothingKeptUnderAKeptProjection() {
        carPlay.session = true
        carPlay.orphanProjecting = true
        manager(); idle()
        assertEquals(0, env.nothingKept)
    }

    @Test fun aKeptProjectionStoppedByTheDriverLeavesNoProjection() { // #126 review: its claim was never released
        carPlay.session = true
        carPlay.orphanProjecting = true
        val m = manager(); idle()
        assertEquals(0, env.nothingKept)
        m.disconnect(); idle()
        assertTrue("CARPLAY stop" in log)
        assertEquals(1, env.nothingKept)
    }

    @Test fun aKeptProjectionThatEndedByItselfIsNoticedWhenHomeIsShown() { // #126 review
        carPlay.session = true
        carPlay.orphanProjecting = true
        val m = manager(); idle()
        m.onHomeShown(emptyList(), null); idle()
        assertEquals("still projecting", 0, env.nothingKept)
        carPlay.session = false // the driver ended it on the phone
        m.onHomeShown(emptyList(), null); idle()
        assertEquals(1, env.nothingKept)
        m.onHomeShown(emptyList(), null); idle()
        assertEquals("once", 1, env.nothingKept)
    }

    /** #126 review: a wireless recovery keeps the stereo's audio source, so its radio does not play for 10 s. */
    @Test fun aWirelessRecoveryThatReconnectsKeepsTheSourceThroughThePause() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, "stream timeout")); idle()
        assertEquals(null, engaged.last()) // the key receivers still follow the stopped engine
        advance(10_000)
        androidAuto.emit(AdapterEvent.Connected); idle()
        assertEquals(listOf("connected", "pause", "connected"), env.audio)
        m.disconnect(); idle()
        assertEquals("release", env.audio.last())
    }

    @Test fun aWirelessRecoveryThatGivesUpReleases() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        repeat(4) {
            androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, "stream timeout")); idle()
            advance(10_000)
        }
        assertTrue(env.audio.none { it == "release" })
        androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, null)); idle()
        assertTrue(m.state.value is SessionState.Failed)
        assertEquals("release", env.audio.last())
    }

    @Test fun aWirelessRecoveryThatResumesIntoABlockReleases() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, "stream timeout")); idle()
        problems = { _, _ -> listOf(Problem.BLUETOOTH_OFF) }
        advance(10_000)
        assertTrue(m.state.value is SessionState.Blocked)
        assertEquals("release", env.audio.last())
        assertEquals(null, engaged.last())
    }

    /**
     * #126 re-review: a session started before start-up decided on a kept projection stops that
     * projection itself (begin); it is no projection "left" from then on. A recovery pause shows Home
     * and the stopped engine reports no session: that is not the kept projection ending.
     */
    @Test fun aKeptProjectionTakenOverByANewSessionIsNotReleasedDuringItsRecovery() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        carPlay.session = true
        carPlay.orphanProjecting = true
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone") // before start-up's decision is posted
        idle()
        assertTrue("begin stopped the kept projection", "CARPLAY stop" in log)
        carPlay.emit(AdapterEvent.Connected); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, "stream timeout")); idle()
        assertTrue(m.state.value is SessionState.Active)
        m.onHomeShown(emptyList(), null); idle()
        assertEquals(0, env.nothingKept)
        assertTrue(env.audio.none { it == "release" })
    }

    @Test fun aKeptProjectionEndingDuringAnotherSessionReleasesNothingMidSession() { // #126 re-review
        paths = listOf(WirelessPath.WIFI_DIRECT)
        androidAuto.session = true
        androidAuto.orphanProjecting = true
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone")
        idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        androidAuto.session = false // the kept Android Auto ended on the phone
        m.onHomeShown(emptyList(), null); idle()
        assertEquals("CarPlay plays: its own end gives the source back", 0, env.nothingKept)
        m.disconnect(); idle()
        assertEquals("release", env.audio.last())
    }

    @Test fun aWifiHoldStillReleases() { // it can last long: the radio plays meanwhile
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        m.onWifiOff(); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        assertEquals("release", env.audio.last())
    }

    @Test fun connectingTheSamePhoneAgainKeepsTheRunningAttempt() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        m.connect("aa:bb", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(1, starts.size)
        m.connect("CC:DD", PhoneKind.IPHONE, "Other"); idle()
        assertEquals(2, starts.size)
    }

    @Test fun blockedRequestsNeverOpenAnEngine() {
        problems = { _, _ -> listOf(Problem.BLUETOOTH_OFF) }
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone")
        idle()
        assertTrue(starts.isEmpty())
        assertEquals(listOf(Problem.BLUETOOTH_OFF), (m.state.value as SessionState.Blocked).problems)
        problems = { _, _ -> emptyList() }
        m.retry(); idle()
        assertEquals(1, starts.size)
    }

    @Test fun anOffCarHotspotIsSwitchedOnOnceAndTheStartTriedAgain() { // #36
        problems = { _, _ -> listOf(Problem.CAR_HOTSPOT_OFF) }
        env.hotspotAvailable = true
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals(1, env.hotspotTries)
        problems = { _, _ -> emptyList() }
        env.hotspotDone!!(true); idle()
        assertEquals(1, starts.size)
    }

    @Test fun aRecoveryIsNotANewStart() { // a stuck car hotspot is restarted once per start (StuckHotspot)
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(1, env.newStarts)
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_NEVER_REACHED_CAR, "no TCP")); idle() // the next path starts
        assertEquals(2, starts.size)
        assertEquals(1, env.newStarts)
        m.disconnect(); idle(); m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(2, env.newStarts)
    }

    @Test fun anOffCarHotspotShowsTurningOnWhileTheSwitchRuns() {
        problems = { _, _ -> listOf(Problem.CAR_HOTSPOT_OFF) }
        env.hotspotAvailable = true
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertTrue((m.state.value as SessionState.Blocked).turningOnHotspot)
        env.hotspotDone!!(false); idle()
        assertFalse((m.state.value as SessionState.Blocked).turningOnHotspot)
    }

    @Test fun aHotspotThatStaysOffIsTriedOnlyOncePerStart() { // #36
        problems = { _, _ -> listOf(Problem.CAR_HOTSPOT_OFF) }
        env.hotspotAvailable = true
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        env.hotspotDone!!(false); idle()
        m.onSettingsChanged(); idle()
        assertEquals(1, env.hotspotTries)
        assertTrue(m.state.value is SessionState.Blocked)
        // Another problem alongside it: no try.
        problems = { _, _ -> listOf(Problem.CAR_HOTSPOT_OFF, Problem.LOCATION_OFF) }
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals(1, env.hotspotTries)
    }

    @Test fun aSettingsChangeChecksABlockedRequestAgain() { // tablet 2026-10-20: stuck on "Add your Wi-Fi password"
        problems = { _, _ -> listOf(Problem.SAME_WIFI_DETAILS) }
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        problems = { _, _ -> emptyList() }
        m.onSettingsChanged(); idle()
        assertEquals(1, starts.size)
        // A running session is left alone.
        m.onSettingsChanged(); idle()
        assertEquals(1, starts.size)
    }

    @Test fun aLostPairingBlocksThatPhoneAndStopsItsAttemptButNotAnotherPhonesSession() {
        val m = manager()
        m.onPairingLost("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        val blocked = m.state.value as SessionState.Blocked
        assertEquals(listOf(Problem.PAIRING_LOST), blocked.problems)
        assertEquals(LinkProblem.PAIRING_LOST, blocked.toLinkState().problem)
        assertEquals("iPhone", blocked.toLinkState().phoneName)
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        m.onPairingLost("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        m.connect("CC:DD", PhoneKind.ANDROID, "Pixel"); idle()
        m.onPairingLost("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertTrue(m.state.value is SessionState.Active)
    }

    @Test fun retryRestartsARunningAttempt() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        m.retry(); idle()
        assertEquals(2, starts.size)
    }

    // --- Paths --------------------------------------------------------------------------------

    @Test fun onlyPathRelatedFailuresMoveToTheNextPathAndTheDriverSeesNoFailureInBetween() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.PHONE_REFUSED_WIFI)); idle()
        assertEquals(listOf("ANDROID_AUTO start WIRELESS WIFI_DIRECT", "ANDROID_AUTO start WIRELESS CAR_HOTSPOT"), starts)
        assertTrue(m.state.value is SessionState.Active)
        assertEquals(2, (m.state.value as SessionState.Active).attempt)
        // The last path failing is shown.
        androidAuto.emit(AdapterEvent.Failed(FailureReason.PHONE_REFUSED_WIFI)); idle()
        assertTrue(m.state.value is SessionState.Failed)
    }

    @Test fun bluetoothFailuresDoNotAbandonThePath() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.BLUETOOTH)); idle()
        assertEquals(1, starts.size)
        assertEquals(FailureReason.BLUETOOTH, (m.state.value as SessionState.Failed).reason)
        assertEquals("Home names the step it failed on", ProgressStage.WAITING_FOR_PHONE, (m.state.value as SessionState.Failed).stage)
    }

    @Test fun theNextSessionStartsOnlyAfterTheEngineFinishedStopping() {
        carPlay.stopsAtOnce = false
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_NEVER_REACHED_CAR)); idle()
        assertEquals("the next path waits for the old teardown", 1, starts.size)
        carPlay.completeStop(); idle()
        assertEquals(2, starts.size)
    }

    @Test fun aDriverDisconnectOfWirelessAndroidAutoKeepsItsGroupButOtherStopsDoNot() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        m.disconnect(); idle()
        assertTrue(log.contains("ANDROID_AUTO stop driver"))
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        m.stop(); idle()
        assertFalse("a plain stop is not a driver Disconnect", log.last() == "ANDROID_AUTO stop driver")
    }

    @Test fun aCarPlayStartReleasesAKeptAndroidAutoGroupButAnAndroidAutoWirelessStartKeepsIt() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        m.disconnect(); idle()
        assertTrue(androidAuto.kept)
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertTrue("wireless Android Auto reuses it", androidAuto.kept)
        m.disconnect(); idle()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        assertFalse(androidAuto.kept)
        assertEquals("CARPLAY start WIRELESS WIFI_DIRECT", starts.last())
    }

    @Test fun aSameWifiAndroidAutoStartReleasesAKeptGroupBeforeItsPreflight() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        m.disconnect(); idle()
        assertTrue(androidAuto.kept)
        paths = listOf(WirelessPath.SAME_WIFI)
        androidAuto.stopsAtOnce = false
        val keptAtPreflight = mutableListOf<Boolean>()
        problems = { _, _ -> keptAtPreflight += androidAuto.kept; emptyList() }
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertTrue("the preflight waits for the release", keptAtPreflight.isEmpty())
        androidAuto.completeStop(); idle()
        assertEquals(listOf(false), keptAtPreflight)
        assertEquals("ANDROID_AUTO start WIRELESS SAME_WIFI", starts.last())
    }

    @Test fun aNotJoinedReadRightAfterTheKeptGroupWentIsCheckedAgainNotBlocked() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        m.disconnect(); idle()
        paths = listOf(WirelessPath.SAME_WIFI)
        var reads = 0
        problems = { _, _ -> if (++reads <= 2) listOf(Problem.SAME_WIFI_NOT_JOINED) else emptyList() }
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertTrue("still starting, not blocked", m.state.value is SessionState.Active)
        advance(600)
        assertEquals("ANDROID_AUTO start WIRELESS SAME_WIFI", starts.last())
        assertTrue(m.state.value is SessionState.Active)
    }

    @Test fun aNotJoinedReadWithNoRecentReleaseStillBlocksAtOnce() {
        val m = manager()
        paths = listOf(WirelessPath.SAME_WIFI)
        problems = { _, _ -> listOf(Problem.SAME_WIFI_NOT_JOINED) }
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertTrue(m.state.value is SessionState.Blocked)
    }

    // --- #144: a start blocked because the network is not up yet ------------------------------

    @Test fun aStartBlockedOnTheNetworkStartsWhenANetworkComesUp() {
        paths = listOf(WirelessPath.SAME_WIFI)
        var wired = false // the stereo's Ethernet has no DHCP address yet after the wake
        problems = { _, _ -> if (wired) emptyList() else listOf(Problem.SAME_WIFI_NOT_JOINED) }
        val m = manager()
        m.onHomeShown("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        assertTrue("watching for a network", env.networkChanged != null)
        env.networkChanged!!(); advance(SessionManager.NETWORK_SETTLE_MILLIS)
        assertTrue("an unrelated change: still blocked", m.state.value is SessionState.Blocked)
        assertEquals("the same watch is kept", 1, env.networkWatches)
        assertTrue(starts.isEmpty())
        wired = true
        repeat(3) { env.networkChanged!!() } // available, then the address: one re-check
        advance(SessionManager.NETWORK_SETTLE_MILLIS); idle()
        assertEquals(listOf("CARPLAY start WIRELESS SAME_WIFI"), starts)
        assertTrue(m.state.value is SessionState.Active)
        assertTrue("the watch ends once the start went ahead", env.networkChanged == null)
    }

    // --- #167: the stereo switches its radios off at ACC off ----------------------------------

    /** A connected wireless CarPlay session; [wifiOn] drives the Wi-Fi preflight. */
    private var wifiOn = true
    private fun connectedWirelessCarPlay(): SessionManager {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        problems = { _, _ -> if (wifiOn) emptyList() else listOf(Problem.WIFI_OFF) }
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        return m
    }

    @Test fun aDropAsWifiTurnsOffHoldsTheSessionWithoutAFailure() {
        val m = connectedWirelessCarPlay()
        // The engine saw the link drop in the same second as the stereo's Wi-Fi went off (tablet log 16:02:21).
        carPlay.emit(AdapterEvent.Retrying(1, FailureReason.LINK_TOO_WEAK, "the connection dropped")); idle()
        wifiOn = false
        m.onWifiOff(); idle()
        val held = m.state.value as SessionState.Blocked
        assertEquals(listOf(Problem.WIFI_OFF), held.problems)
        assertEquals("CC:DD", held.request.phoneAddress)
        assertTrue("the engine is stopped, not left retrying", "CARPLAY stop" in log)
        assertFalse(carPlay.session)
        // The engine's own retries while the radio is off are not this manager's any more.
        carPlay.emit(AdapterEvent.Failed(FailureReason.WIFI_SETUP_FAILED, "no Wi-Fi")); idle()
        advance(30_000)
        assertTrue(m.state.value is SessionState.Blocked)
        assertEquals("no restarts while Wi-Fi is off", 1, starts.size)
        val health = m.health.value.single()
        assertEquals("no failure counted", 1, health.attempts)
        assertTrue(health.lastProblems.isEmpty())
    }

    @Test fun wifiOffBeforeTheDropHoldsTheSessionToo() {
        val m = connectedWirelessCarPlay()
        wifiOn = false
        m.onWifiOff(); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        carPlay.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, "the connection dropped")); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        assertEquals(1, m.health.value.single().attempts)
    }

    @Test fun aFailureJustBeforeWifiOffIsHeldButAnOlderOneStays() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        problems = { _, _ -> if (wifiOn) emptyList() else listOf(Problem.WIFI_OFF) }
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, "the connection dropped")); idle()
        assertTrue(m.state.value is SessionState.Failed)
        advance(1_000)
        wifiOn = false
        m.onWifiOff(); idle()
        assertTrue("the drop was the radios going off", m.state.value is SessionState.Blocked)

        m.stop(); idle()
        wifiOn = true
        m.onWifiOn(); idle()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, "the connection dropped")); idle()
        advance(5_000)
        wifiOn = false
        m.onWifiOff(); idle()
        assertTrue("a failure seconds before Wi-Fi went off stays a failure", m.state.value is SessionState.Failed)
    }

    @Test fun wifiBackRestartsTheHeldSessionAtAttemptOne() {
        val m = connectedWirelessCarPlay()
        carPlay.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, "the connection dropped")); idle()
        assertTrue("a wireless recovery is pending", m.state.value.isActive)
        wifiOn = false
        m.onWifiOff(); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        advance(60_000)
        assertEquals("the pending recovery does not start on a dead radio", 1, starts.size)
        wifiOn = true
        m.onWifiOn(); idle()
        assertEquals("the radio settles first", 1, starts.size)
        advance(SessionManager.NETWORK_SETTLE_MILLIS); idle()
        assertEquals(listOf("CARPLAY start WIRELESS WIFI_DIRECT", "CARPLAY start WIRELESS WIFI_DIRECT"), starts)
        val active = m.state.value as SessionState.Active
        assertEquals(1, active.attempt)
        assertEquals(SessionState.Phase.Starting, active.phase)
        assertEquals(1, carPlay.plan!!.attempt)
        assertEquals("CC:DD", carPlay.plan!!.phoneAddress)
        // Only one start for Wi-Fi's broadcast and the network watch together.
        env.networkChanged?.invoke(); advance(SessionManager.NETWORK_SETTLE_MILLIS); idle()
        assertEquals(2, starts.size)
    }

    @Test fun aNetworkChangeWhileWifiIsStillOffDoesNotStartTheHeldSession() {
        // The preflight passes (as a car-hotspot path's would); only Wi-Fi coming back starts it.
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        m.onWifiOff(); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        env.networkChanged!!(); advance(SessionManager.NETWORK_SETTLE_MILLIS); idle()
        assertEquals(1, starts.size)
        m.onWifiOn(); advance(SessionManager.NETWORK_SETTLE_MILLIS); idle()
        assertEquals(2, starts.size)
    }

    /** Both engines switch the car hotspot on during a start, and the stereo turns the Wi-Fi client off for it (#32). */
    @Test fun aCarHotspotSessionIsLeftAloneWhenTheWifiClientGoesOff() {
        paths = listOf(WirelessPath.CAR_HOTSPOT)
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        m.onWifiOff(); idle()
        assertTrue("a starting hotspot session goes on", m.state.value.isActive)
        carPlay.emit(AdapterEvent.Connected); idle()
        m.onWifiOff(); idle()
        assertEquals(SessionState.Phase.Connected, (m.state.value as SessionState.Active).phase)
        assertFalse("CARPLAY stop" in log)
        // Nor is a hotspot failure seconds before the client went off taken for the radios going off.
        carPlay.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, "the connection dropped")); idle()
        advance(30_000)
        m.onWifiOff(); idle()
        assertFalse(m.state.value is SessionState.Blocked)
    }

    @Test fun carPlaySameWifiOverEthernetIsLeftAloneButOverWifiIsHeld() { // #87
        paths = listOf(WirelessPath.SAME_WIFI)
        env.sameWifiWired = true
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        m.onWifiOff(); idle()
        assertEquals(SessionState.Phase.Connected, (m.state.value as SessionState.Active).phase)

        m.onWifiOn(); idle()
        env.sameWifiWired = false
        m.connect("EE:FF", PhoneKind.IPHONE, "iPhone 2"); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        m.onWifiOff(); idle()
        assertTrue(m.state.value is SessionState.Blocked)
    }

    @Test fun theRestartAfterTheWifiHoldMaySwitchTheCarHotspotOnAgain() { // #36
        paths = listOf(WirelessPath.CAR_HOTSPOT, WirelessPath.WIFI_DIRECT)
        var hotspotOn = false
        problems = { _, path -> if (path == WirelessPath.CAR_HOTSPOT && !hotspotOn) listOf(Problem.CAR_HOTSPOT_OFF) else emptyList() }
        env.hotspotAvailable = true
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(1, env.hotspotTries)
        hotspotOn = true
        env.hotspotDone!!(true); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_NEVER_REACHED_CAR, "no TCP")); idle()
        assertEquals(WirelessPath.WIFI_DIRECT, carPlay.plan!!.path)
        carPlay.emit(AdapterEvent.Connected); idle()
        hotspotOn = false // the car went off: hotspot and Wi-Fi with it
        m.onWifiOff(); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        m.onWifiOn(); advance(SessionManager.NETWORK_SETTLE_MILLIS); idle()
        assertEquals("the restart is a new start: one switch-on of its own", 2, env.hotspotTries)
    }

    @Test fun aNetworkChangeDuringTheSettleStillMakesOneStart() {
        val m = connectedWirelessCarPlay()
        wifiOn = false
        m.onWifiOff(); idle()
        wifiOn = true
        m.onWifiOn(); idle()
        advance(SessionManager.NETWORK_SETTLE_MILLIS / 2)
        env.networkChanged!!() // the Wi-Fi network comes up inside the settle
        advance(SessionManager.NETWORK_SETTLE_MILLIS * 3); idle()
        assertEquals(2, starts.size)
        assertEquals(1, (m.state.value as SessionState.Active).attempt)
    }

    @Test fun wifiOffWithNoSessionDoesNothing() {
        val m = manager()
        m.onWifiOff(); idle()
        assertEquals(SessionState.Idle, m.state.value)
        m.onWifiOn(); advance(SessionManager.NETWORK_SETTLE_MILLIS); idle()
        assertEquals(SessionState.Idle, m.state.value)
        assertTrue(log.isEmpty())
    }

    @Test fun wifiOffDoesNotTouchAUsbSession() {
        usbPresent = true
        val m = manager()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        m.onWifiOff(); idle()
        assertEquals(SessionState.Phase.Connected, (m.state.value as SessionState.Active).phase)
        assertFalse("CARPLAY stop" in log)
    }

    @Test fun disconnectDuringTheWifiHoldEndsItCleanly() {
        val m = connectedWirelessCarPlay()
        wifiOn = false
        m.onWifiOff(); idle()
        m.disconnect(); idle()
        assertEquals(SessionState.Idle, m.state.value)
        assertTrue("the network watch ends", env.networkChanged == null)
        wifiOn = true
        m.onWifiOn(); advance(SessionManager.NETWORK_SETTLE_MILLIS); idle()
        assertEquals("Wi-Fi coming back starts nothing after Disconnect", 1, starts.size)
        assertEquals(SessionState.Idle, m.state.value)
    }

    @Test fun stopBetweenWifiBackAndTheSettleStartsNothing() {
        val m = connectedWirelessCarPlay()
        wifiOn = false
        m.onWifiOff(); idle()
        wifiOn = true
        m.onWifiOn(); idle()
        m.stop(); idle()
        advance(SessionManager.NETWORK_SETTLE_MILLIS); idle()
        assertEquals(1, starts.size)
        assertEquals(SessionState.Idle, m.state.value)
    }

    @Test fun aStartBlockedOnSomethingElseDoesNotWatchTheNetwork() {
        paths = listOf(WirelessPath.SAME_WIFI)
        problems = { _, _ -> listOf(Problem.SAME_WIFI_NOT_JOINED, Problem.LOCATION_OFF) }
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        problems = { _, _ -> listOf(Problem.SAME_WIFI_DETAILS) }
        m.retry(); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        assertEquals(0, env.networkWatches)
    }

    @Test fun leavingTheBlockedStartStopsWatchingTheNetwork() {
        paths = listOf(WirelessPath.SAME_WIFI)
        problems = { _, _ -> listOf(Problem.SAME_WIFI_NOT_JOINED) }
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        val changed = env.networkChanged!!
        m.disconnect(); idle()
        assertTrue("Disconnect ends the watch", env.networkChanged == null)
        problems = { _, _ -> emptyList() }
        changed(); advance(SessionManager.NETWORK_SETTLE_MILLIS)
        assertTrue("a late network change after Disconnect starts nothing", starts.isEmpty())
        assertEquals(SessionState.Idle, m.state.value)

        problems = { _, _ -> listOf(Problem.SAME_WIFI_NOT_JOINED) }
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        m.dismissFailure(); idle()
        assertTrue("Back ends the watch", env.networkChanged == null)

        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        advance(SessionManager.NETWORK_WAIT_MILLIS)
        assertTrue("the watch gives up after its limit", env.networkChanged == null)
        assertTrue(m.state.value is SessionState.Blocked)
        assertEquals(3, env.networkWatches)
    }

    @Test fun reconnectingOnTheSamePathReusesTheKeptGroupAndKeepsTheNormalDeadlines() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        m.disconnect(); idle()
        val stopsBefore = log.count { it == "ANDROID_AUTO stop" }
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals("no release: the engine adopts the kept group", stopsBefore, log.count { it == "ANDROID_AUTO stop" })
        assertTrue(androidAuto.kept)
        assertEquals("ANDROID_AUTO start WIRELESS WIFI_DIRECT", starts.last())
        assertTrue("no switch allowance for the same path", notes.none { "switching from" in it })
    }

    @Test fun aPathSwitchGetsTheSwitchAllowanceAndReleasesTheKeptGroupOnlyThen() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        m.disconnect(); idle()
        assertTrue(androidAuto.kept)
        paths = listOf(WirelessPath.SAME_WIFI)
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertFalse("released for the different path", androidAuto.kept)
        assertEquals("ANDROID_AUTO start WIRELESS SAME_WIFI", starts.last())
        assertTrue(notes.any { "switching from WIFI_DIRECT" in it })
    }

    @Test fun bluetoothOffOrTheKeptPhoneGoingReleasesTheKeptGroup() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        m.disconnect(); idle()
        m.releaseKeptGroup("Bluetooth off"); idle()
        assertFalse(androidAuto.kept)
        m.releaseKeptGroup("Bluetooth off"); idle()
        assertEquals("nothing kept, nothing stopped", 1, log.count { it == "ANDROID_AUTO stop" })
    }

    @Test fun switchingEnginesStopsTheOtherFirst() {
        androidAuto.stopsAtOnce = false
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(1, starts.size)
        androidAuto.completeStop(); idle()
        assertEquals(listOf("ANDROID_AUTO start WIRELESS WIFI_DIRECT", "CARPLAY start WIRELESS WIFI_DIRECT"), starts)
    }

    @Test fun eventsFromAStoppedSessionAreIgnored() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        val old = androidAuto.listener!!
        m.stop(); idle()
        old(AdapterEvent.Connected); idle()
        assertEquals(SessionState.Idle, m.state.value)
    }

    // --- Triggers (ported v1 regressions) -----------------------------------------------------

    @Test fun usbReattachDuringAUsbSessionIsLeftToTheEngine() {
        val m = manager()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED)); idle()
        repeat(5) { m.onUsbPhone(PhoneKind.IPHONE, "iPhone", Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED)) }
        idle()
        assertEquals(listOf("CARPLAY start USB null"), starts)
    }

    @Test fun usbAttachRightAfterTheDriverStoppedDoesNotRestart() {
        val m = manager()
        usbPresent = true // still plugged in when the driver stops: the next attach is re-enumeration
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        m.disconnect(); idle()
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        assertEquals(1, starts.size)
        advance(SessionManager.REENUMERATION_WINDOW_MILLIS + 1)
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        assertEquals(2, starts.size)
    }

    @Test fun aPhoneUnpluggedBeforeTheDriverStoppedStartsWhenPluggedIn() { // tablet 2026-10-20
        val m = manager()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        usbPresent = false
        m.disconnect(); idle()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals(2, starts.size)
    }

    @Test fun bluetoothNeverInterruptsARunningSessionAndRespectsThePause() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        m.onBluetoothPhone("CC:DD", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals(1, starts.size)
        // It is offered instead, once.
        assertEquals("Pixel", m.pendingSwitch.value?.phoneName)
        assertEquals(Transport.WIRELESS, m.pendingSwitch.value?.transport)
        m.declineSwitch()
        m.onBluetoothPhone("CC:DD", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals(null, m.pendingSwitch.value)
        m.disconnect(); idle()
        m.onBluetoothPhone("CC:DD", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals(1, starts.size)
    }

    @Test fun aPluggedInPhoneIsNeverStartedWirelesslyByItself() {
        usbPresent = true
        val m = manager()
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertTrue(starts.isEmpty())
        // During its USB session, the same phone's Bluetooth is not offered as a wireless switch.
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(listOf("CARPLAY start USB null"), starts)
        assertEquals(null, m.pendingSwitch.value)
        // With USB auto-start off, the driver chose not to use the cable: wireless starts as before.
        m.stop(); idle()
        env.autoConnectUsb = false
        m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals("CARPLAY start WIRELESS WIFI_DIRECT", starts.last())
    }

    // --- A stereo whose Bluetooth is an external module ------------------------------------------

    @Test fun wirelessIsBlockedForBothEnginesBeforeAnyEngineStarts() {
        env.wirelessUnavailable = true
        env.warmUpAvailable = true
        val m = manager()
        for (kind in listOf(PhoneKind.IPHONE, PhoneKind.ANDROID)) {
            m.connect("AA:BB", kind, "Phone"); idle()
            val blocked = m.state.value as SessionState.Blocked
            assertEquals(kind.engine, blocked.request.engine)
            assertEquals(listOf(Problem.EXTERNAL_BLUETOOTH), blocked.problems)
            assertEquals(com.carlink.core.core.LinkProblem.EXTERNAL_BLUETOOTH, m.state.value.toLinkState().problem)
        }
        // No engine, no settings write (no Wi-Fi Direct group), no Bluetooth warm-up.
        assertTrue(starts.isEmpty())
        assertTrue(applied.isEmpty())
        assertEquals(0, env.warmUps)
        // Try again stays blocked; it does not loop through the engines.
        m.retry(); idle()
        assertTrue(starts.isEmpty())
        assertTrue(m.state.value is SessionState.Blocked)
    }

    @Test fun usbIsNeverBlockedOnAStereoWithAnExternalModule() {
        env.wirelessUnavailable = true
        val m = manager()
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        assertEquals(listOf("ANDROID_AUTO start USB null"), starts)
        m.stop(); idle()
        m.connect(null, PhoneKind.IPHONE, "iPhone", Transport.USB); idle()
        assertEquals("CARPLAY start USB null", starts.last())
        assertTrue(m.state.value is SessionState.Active)
    }

    @Test fun automaticWirelessStartsAreSkippedOnAStereoWithAnExternalModule() {
        env.wirelessUnavailable = true
        val m = manager()
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        m.onBluetoothPhone("CC:DD", PhoneKind.ANDROID, "Pixel"); idle()
        assertTrue(starts.isEmpty())
        // Skipped, not blocked: Home keeps its ready state instead of showing a failure on its own.
        assertEquals(SessionState.Idle, m.state.value)
        // And a USB session gets no wireless switch offer.
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        m.onBluetoothPhone("EE:FF", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(null, m.pendingSwitch.value)
    }

    @Test fun twoPhonesOfBothKindsOnBluetoothAskInsteadOfRacing() {
        val m = manager()
        env.connected = listOf(PhoneOption("EE:FF", "iPhone", PhoneKind.IPHONE, present = true))
        m.onBluetoothPhone("CC:DD", PhoneKind.ANDROID, "Pixel"); idle()
        assertTrue("nothing starts while the driver chooses", starts.isEmpty())
        assertEquals(listOf("EE:FF", "CC:DD"), m.pendingChoice.value?.map { it.address })
        m.choosePhone(m.pendingChoice.value!!.first { it.kind == PhoneKind.IPHONE }); idle()
        assertEquals(null, m.pendingChoice.value)
        assertEquals(Engine.CARPLAY, (m.state.value as SessionState.Active).request.engine)
        // One phone only: it starts as before.
        m.stop(); idle(); env.connected = emptyList()
    }

    @Test fun theModuleSettingUnblocksAndroidAutoAndModuleCarPlay() {
        // DeviceEnvironment: blocked only for the four external classifications; the setting lifts it for Android Auto only.
        for (stereo in com.carlink.core.detect.StereoBluetooth.entries) {
            val expected = stereo == com.carlink.core.detect.StereoBluetooth.ZLINK_DAEMON ||
                stereo == com.carlink.core.detect.StereoBluetooth.ZJ_SOCKET ||
                stereo == com.carlink.core.detect.StereoBluetooth.FYT_MODULE ||
                stereo == com.carlink.core.detect.StereoBluetooth.EXTERNAL_UNKNOWN
            for (engine in Engine.entries) {
                // An answering ZLink daemon carries Android Auto without the opt-in (moduleEnabled).
                val auto = stereo == com.carlink.core.detect.StereoBluetooth.ZLINK_DAEMON && engine == Engine.ANDROID_AUTO
                assertEquals("$stereo $engine", expected && !auto, DeviceEnvironment.wirelessBlocked(stereo, moduleOn = false, engine))
            }
            assertEquals(stereo.name, false, DeviceEnvironment.wirelessBlocked(stereo, moduleOn = true, Engine.ANDROID_AUTO))
            // CarPlay through the module: an answering ZLink daemon (#24), FYT's /dev/rf_serial (#11) or a ZJ
            // daemon's /dev/socket/zj_bt_socket (#97), only with the opt-in.
            val carried = stereo == com.carlink.core.detect.StereoBluetooth.ZLINK_DAEMON ||
                stereo == com.carlink.core.detect.StereoBluetooth.FYT_MODULE ||
                stereo == com.carlink.core.detect.StereoBluetooth.ZJ_SOCKET
            assertEquals(stereo.name, expected && !carried, DeviceEnvironment.wirelessBlocked(stereo, moduleOn = true, Engine.CARPLAY))
        }
        env.blockedFor = { DeviceEnvironment.wirelessBlocked(com.carlink.core.detect.StereoBluetooth.EXTERNAL_UNKNOWN, moduleOn = true, it) }
        val m = manager()
        // Home's wireless auto-start still skips an iPhone (checked first: a session end starts a cooldown).
        m.onHomeShown("EE:FF", PhoneKind.IPHONE, "iPhone"); idle()
        assertTrue(starts.isEmpty())
        assertEquals(SessionState.Idle, m.state.value)
        // Android Auto starts wirelessly...
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals(listOf("ANDROID_AUTO start WIRELESS WIFI_DIRECT"), starts)
        m.stop(); idle()
        // ...CarPlay stays blocked with "Wireless isn't available on this stereo yet", before any engine.
        m.connect("EE:FF", PhoneKind.IPHONE, "iPhone"); idle()
        val blocked = m.state.value as SessionState.Blocked
        assertEquals(listOf(Problem.EXTERNAL_BLUETOOTH), blocked.problems)
        assertEquals(com.carlink.core.core.LinkProblem.EXTERNAL_BLUETOOTH, m.state.value.toLinkState().problem)
        assertEquals(1, starts.size)
    }

    @Test fun aStartBlockedByAnEarlyStereoProbeStartsWhenTheProbeChanges() {
        // 2026-11-15: the car woke, the first probe said "external module", the next said otherwise.
        env.wirelessUnavailable = true
        val m = manager()
        m.connect("EE:FF", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(listOf(Problem.EXTERNAL_BLUETOOTH), (m.state.value as SessionState.Blocked).problems)
        env.wirelessUnavailable = false
        env.stereoChanged!!.invoke(); idle()
        assertEquals(listOf("CARPLAY start WIRELESS WIFI_DIRECT"), starts)
    }

    @Test fun aStereoProbeThatStillBlocksDoesNotRestart() {
        env.wirelessUnavailable = true
        val m = manager()
        m.connect("EE:FF", PhoneKind.IPHONE, "iPhone"); idle()
        env.stereoChanged!!.invoke(); idle()
        assertTrue(starts.isEmpty())
        assertTrue(m.state.value is SessionState.Blocked)
    }

    @Test fun aStereoProbeAfterTheDriverMovedOnDoesNothing() {
        env.wirelessUnavailable = true
        val m = manager()
        m.connect("EE:FF", PhoneKind.IPHONE, "iPhone"); idle()
        m.stop()
        env.wirelessUnavailable = false
        env.stereoChanged!!.invoke(); idle()
        assertTrue(starts.isEmpty())
    }

    @Test fun theEnginesOwnRefusalStillShowsTheExternalBluetoothProblem() {
        env.blockedFor = { DeviceEnvironment.wirelessBlocked(com.carlink.core.detect.StereoBluetooth.EXTERNAL_UNKNOWN, moduleOn = true, it) }
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.EXTERNAL_BLUETOOTH, "this unit's Bluetooth is an external module")); idle()
        val failed = m.state.value as SessionState.Failed
        assertEquals(FailureReason.EXTERNAL_BLUETOOTH, failed.reason)
        assertEquals("not path-related: no second path", 1, starts.size)
        assertEquals(com.carlink.core.core.LinkProblem.EXTERNAL_BLUETOOTH, failed.toLinkState().problem)
    }

    @Test fun theModuleSettingPicksTheEngineRouteOnlyWhereAModuleWasFound() {
        val zbt = com.andrerinas.openheadunit.connection.ExternalBtTransportPolicy.Route.ZBT
        val blink = com.andrerinas.openheadunit.connection.ExternalBtTransportPolicy.Route.BLINK
        val zj = com.andrerinas.openheadunit.connection.ExternalBtTransportPolicy.Route.ZJ_SOCKET
        for (stereo in com.carlink.core.detect.StereoBluetooth.entries) {
            val auto = if (stereo == com.carlink.core.detect.StereoBluetooth.ZLINK_DAEMON) zbt else null
            assertEquals(stereo.name, auto, DeviceEnvironment.moduleRoute(stereo, moduleOn = false))
            val expected = when (stereo) {
                com.carlink.core.detect.StereoBluetooth.ZLINK_DAEMON, com.carlink.core.detect.StereoBluetooth.EXTERNAL_UNKNOWN -> zbt
                com.carlink.core.detect.StereoBluetooth.FYT_MODULE -> blink
                com.carlink.core.detect.StereoBluetooth.ZJ_SOCKET -> zj
                else -> null
            }
            assertEquals(stereo.name, expected, DeviceEnvironment.moduleRoute(stereo, moduleOn = true))
            // Every stereo the setting unblocks gets a module route; none is unblocked onto Android's own radio.
            if (stereo.blocksWireless) assertEquals(stereo.name, true, DeviceEnvironment.moduleRoute(stereo, true) != null)
        }
    }

    @Test fun aFailedJoinOnSameWifiNamesTheNetworkThatMayBeThePhonesOwn() {
        env.ownHotspot = "Weekend"
        fun fail(path: WirelessPath, reason: FailureReason): SessionState.Failed {
            paths = listOf(path)
            val m = manager()
            m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
            androidAuto.emit(AdapterEvent.Failed(reason, null)); idle()
            return m.state.value as SessionState.Failed
        }
        val refused = fail(WirelessPath.SAME_WIFI, FailureReason.PHONE_REFUSED_WIFI)
        assertEquals("Weekend", refused.ownHotspot)
        assertEquals("Weekend", refused.toLinkState().ownHotspot)
        assertEquals("Weekend", fail(WirelessPath.SAME_WIFI, FailureReason.PHONE_NEVER_REACHED_CAR).ownHotspot)
        assertEquals("not about the Wi-Fi", null, fail(WirelessPath.SAME_WIFI, FailureReason.PHONE_DID_NOT_ANSWER).ownHotspot)
        assertEquals("not this network", null, fail(WirelessPath.WIFI_DIRECT, FailureReason.PHONE_REFUSED_WIFI).ownHotspot)
        assertEquals("uses the phone's hotspot on purpose", null,
            fail(WirelessPath.HEADUNIT_SERVER, FailureReason.PHONE_NEVER_REACHED_CAR).ownHotspot)
    }

    // --- The module, tried once when this screen's Bluetooth stays unanswered (#183) ---

    @Test fun anUnansweredStartTriesTheModuleOnceInTheSameRequest() {
        env.moduleWorthTrying = true
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.PHONE_DID_NOT_ANSWER, "silent")); idle()
        assertTrue("the driver sees it retry, not fail", (m.state.value as SessionState.Active).phase is SessionState.Phase.Retrying)
        assertTrue(env.tryingModule)
        assertEquals(2, starts.size)
        androidAuto.emit(AdapterEvent.Failed(FailureReason.PHONE_DID_NOT_ANSWER, "silent")); idle()
        assertEquals(FailureReason.PHONE_DID_NOT_ANSWER, (m.state.value as SessionState.Failed).reason)
        assertEquals("one switch, then it stops", 2, starts.size)
        assertEquals(1, env.moduleTries)
        assertFalse("the next start begins on this screen's Bluetooth again", env.tryingModule)
    }

    @Test fun aModuleTryThatConnectsGoesOnAsUsual() {
        env.moduleWorthTrying = true
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.BLUETOOTH, "refused")); idle()
        carPlay.emit(AdapterEvent.Progress(3, 4, ProgressStage.JOINING_WIFI)); idle()
        assertTrue("sending the Wi-Fi details proves nothing yet", env.reached.isEmpty())
        carPlay.emit(AdapterEvent.Connected); idle()
        assertEquals(SessionState.Phase.Connected, (m.state.value as SessionState.Active).phase)
        assertEquals(listOf<Pair<Engine, String?>>(Engine.CARPLAY to "AA:BB"), env.reached)
    }

    @Test fun aModuleThatCannotBeReachedShowsWhatFailedFirst() {
        env.moduleWorthTrying = true
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.PHONE_DID_NOT_ANSWER, "silent")); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.EXTERNAL_MODULE, "no daemon")); idle()
        assertEquals(FailureReason.PHONE_DID_NOT_ANSWER, (m.state.value as SessionState.Failed).reason)
    }

    @Test fun aPhoneThatAnsweredOrAnotherFailureNeverSwitchesTheBluetooth() {
        env.moduleWorthTrying = true
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Progress(2, 4, ProgressStage.HANDSHAKE)); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.BLUETOOTH, "dropped")); idle()
        assertTrue(m.state.value is SessionState.Failed)
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.PHONE_REFUSED_WIFI, "password")); idle()
        assertTrue(m.state.value is SessionState.Failed)
        paths = listOf(WirelessPath.HEADUNIT_SERVER)
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.PHONE_DID_NOT_ANSWER, "silent")); idle()
        assertTrue(m.state.value is SessionState.Failed)
        assertEquals(0, env.moduleTries)
    }

    @Test fun onlySessionsThatUseBluetoothSayWhichBluetoothWorks() {
        paths = listOf(WirelessPath.HEADUNIT_SERVER)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        m.stop(); idle()
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        assertTrue(env.reached.isEmpty())
    }

    @Test fun anUnreachableModuleFailsOnceAndPointsToTheCable() {
        env.blockedFor = { DeviceEnvironment.wirelessBlocked(com.carlink.core.detect.StereoBluetooth.EXTERNAL_UNKNOWN, moduleOn = true, it) }
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.EXTERNAL_MODULE, "the stereo's Bluetooth module could not be reached over BLINK")); idle()
        val failed = m.state.value as SessionState.Failed
        assertEquals(FailureReason.EXTERNAL_MODULE, failed.reason)
        assertEquals("not path-related: no second path", 1, starts.size)
        assertEquals(com.carlink.core.core.LinkProblem.EXTERNAL_MODULE, failed.toLinkState().problem)
    }

    @Test fun usbSessionEndsWhenThePhoneStaysUnplugged() {
        val m = manager()
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        m.onUsbDetached()
        advance(SessionManager.USB_GONE_GRACE_MILLIS + 1)
        assertEquals(SessionState.Idle, m.state.value)
        assertEquals(listOf("ANDROID_AUTO stop", "home"), log.takeLast(2))
    }

    @Test fun usbSessionSurvivesAReenumerationDetach() {
        usbPresent = true
        val m = manager()
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        m.onUsbDetached()
        advance(SessionManager.USB_GONE_GRACE_MILLIS + 1)
        assertTrue(m.state.value is SessionState.Active)
    }

    @Test fun anOrphanedSessionIsStoppedAtStartup() {
        androidAuto.session = true
        manager()
        idle()
        assertEquals(listOf("ANDROID_AUTO stop"), log)
    }

    @Test fun aSessionKeptAcrossARestartIsStoppedBeforeANewOneStartsOverIt() {
        val m = manager()
        idle()
        androidAuto.session = true // kept after this process restarted; the manager never adopted it
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals(listOf("ANDROID_AUTO stop", "ANDROID_AUTO start WIRELESS WIFI_DIRECT"), log.takeLast(2))
    }

    @Test fun theDriverExitingPausesAutomaticStarts() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Ended(byUser = true)); idle()
        assertEquals(SessionState.Idle, m.state.value)
        assertTrue(env.autoConnectPaused)
    }

    @Test fun aSecondUsbPhoneAsksBeforeTakingOver() {
        val m = manager()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        assertEquals("nothing replaced yet", 1, starts.size)
        assertEquals("Pixel", m.pendingSwitch.value?.phoneName)
        m.declineSwitch(); idle()
        assertEquals(null, m.pendingSwitch.value)
        assertEquals(1, starts.size)
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        m.acceptSwitch(); idle()
        assertEquals(listOf("CARPLAY start USB null", "ANDROID_AUTO start USB null"), starts)
    }

    @Test fun aRealPlugInRightAfterStoppingAWirelessSessionStarts() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        m.disconnect(); idle()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals(listOf("ANDROID_AUTO start WIRELESS WIFI_DIRECT", "CARPLAY start USB null"), starts)
    }

    @Test fun unpluggingAConnectedUsbPhoneReturnsHomeQuickly() {
        val m = manager()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        m.onUsbDetached()
        advance(SessionManager.USB_GONE_CONNECTED_GRACE_MILLIS + 1)
        assertEquals(SessionState.Idle, m.state.value)
        assertEquals("home", log.last())
    }

    @Test fun unpluggingAPhoneClearsItsBlockedUsbRequest() { // tablet 2026-10-20: "Allow" stayed after unplugging
        val m = manager()
        problems = { _, _ -> listOf(Problem.VPN_CONSENT) }
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        usbPresent = false
        m.onUsbDetached()
        advance(SessionManager.USB_GONE_GRACE_MILLIS + 1)
        assertEquals(SessionState.Idle, m.state.value)
    }

    @Test fun aReplugWithinTheGraceKeepsTheBlockedRequest() {
        val m = manager()
        problems = { _, _ -> listOf(Problem.VPN_CONSENT) }
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        usbPresent = true // the phone is back within the grace
        m.onUsbDetached()
        advance(SessionManager.USB_GONE_GRACE_MILLIS + 1)
        assertTrue(m.state.value is SessionState.Blocked)
    }

    @Test fun dismissingAFailureGoesIdleAndHomeDoesNotRestartItAtOnce() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_DID_NOT_JOIN)); idle()
        assertTrue(m.state.value is SessionState.Failed)
        m.dismissFailure(); idle()
        assertTrue(m.state.value is SessionState.Idle)
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals("cooldown holds the automatic start", 1, starts.size)
        advance(SessionManager.HOME_AUTO_START_COOLDOWN_MILLIS + 1)
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals("a later Home start is normal again", 2, starts.size)
    }

    @Test fun dismissDoesNothingWhileASessionRuns() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        m.dismissFailure(); idle()
        assertTrue(m.state.value is SessionState.Active)
    }

    @Test fun homeShownConnectsTheLastPhoneOnceAndRespectsThePause() {
        val m = manager()
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(listOf("CARPLAY start WIRELESS WIFI_DIRECT"), starts)
        m.stop(); idle()
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals("cooldown", 1, starts.size)
        advance(SessionManager.HOME_AUTO_START_COOLDOWN_MILLIS + 1)
        env.autoConnectPaused = true
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals("paused by the driver", 1, starts.size)
    }

    @Test fun accOnLiftsTheHomeCooldownsButNotThePause() {
        val m = manager()
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        m.stop(); idle()
        m.onCarStarted()
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals("the car started: no cooldown", 2, starts.size)
        m.stop(); idle()
        env.autoConnectPaused = true
        m.onCarStarted()
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals("paused by the driver", 2, starts.size)
    }

    /** #132: the parked car lost the iPhone, so the drive ended as a failure; the next ACC on started nothing. */
    @Test fun accOnStartsAgainAfterTheLastDriveEndedAsAFailure() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_DID_NOT_ANSWER)); idle()
        assertTrue("${m.state.value}", m.state.value is SessionState.Failed)
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals("Home alone leaves the failure on screen", 1, starts.size)
        m.onCarStarted(); m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals("a failure from this moment is no last drive's", 1, starts.size)
        sleptMillis += SessionManager.QUIET_AFTER_FAILURE_MILLIS // the parked stereo sleeps: uptime stands still
        m.onCarStarted(); idle()
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals("the car started", 2, starts.size)
        assertTrue("${m.state.value}", m.state.value is SessionState.Active)
    }

    /** The whole of #132: a drive that worked, the phone out of reach, the recoveries used up, then the next drive. */
    @Test fun accOnStartsAgainAfterAWorkingDriveRanOutOfRecoveries() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        repeat(5) { carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_DID_NOT_ANSWER)); idle(); advance(10_000) }
        assertTrue("${m.state.value}", m.state.value is SessionState.Failed)
        val before = starts.size
        sleptMillis += 20 * 60_000L
        m.onCarStarted(); m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(before + 1, starts.size)
    }

    @Test fun accOnKeepsAFailureTheDriverMustActOn() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.VPN_CONSENT_DENIED)); idle()
        sleptMillis += 20 * 60_000L
        m.onCarStarted(); idle()
        assertTrue("${m.state.value}", m.state.value is SessionState.Failed)
    }

    @Test fun accOnKeepsTheFailureWhileTheDriverPausedAutomaticStarts() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_DID_NOT_ANSWER)); idle()
        env.autoConnectPaused = true
        sleptMillis += 20 * 60_000L
        m.onCarStarted(); idle()
        assertTrue("${m.state.value}", m.state.value is SessionState.Failed)
    }

    @Test fun unpluggingAUsbPhoneNeverStartsTheLastWirelessPhone() {
        val m = manager()
        m.onUsbPhone(PhoneKind.ANDROID, "S25", null); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        m.onUsbDetached()
        advance(SessionManager.USB_GONE_CONNECTED_GRACE_MILLIS + 1)
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(listOf("ANDROID_AUTO start USB null"), starts)
        assertTrue(env.autoConnectPaused)
    }

    // --- RELIABILITY_AUDIT 2026-10-09: truthful progress and the stall watchdog -----------------

    private fun active(m: SessionManager) = m.state.value as SessionState.Active
    private fun link(m: SessionManager) = m.state.value.toLinkState()

    @Test fun finishedStepsAndThePicturesTimeReachHome() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE)); idle()
        advance(800)
        androidAuto.emit(AdapterEvent.Progress(2, 4, ProgressStage.HANDSHAKE)); idle()
        advance(1_400)
        androidAuto.emit(AdapterEvent.Progress(3, 4, ProgressStage.JOINING_WIFI)); idle()
        assertEquals(mapOf(1 to 800L, 2 to 1_400L), link(m).stepMillis)
        assertEquals(WirelessPath.WIFI_DIRECT, link(m).path)
        assertEquals(null, link(m).connectedAt)
        advance(500)
        androidAuto.emit(AdapterEvent.Connected); idle()
        assertEquals(500L, link(m).stepMillis[3])
        assertEquals(android.os.SystemClock.uptimeMillis(), link(m).connectedAt)
        // The picture is lost: a new wait, its old timings and connected time gone.
        androidAuto.emit(AdapterEvent.Retrying(1, FailureReason.LINK_TOO_WEAK)); idle()
        assertEquals(emptyMap<Int, Long>(), link(m).stepMillis)
        assertEquals(null, link(m).connectedAt)
    }

    @Test fun aUsbPhoneThatNeverAnswersIsSaidSoAfterTenSeconds() {
        // K4.4: the hint was wireless-only, so a locked phone or a stale accessory showed a busy bar.
        val m = manager()
        m.onUsbPhone(PhoneKind.ANDROID, "S25", null); idle()
        androidAuto.emit(AdapterEvent.Progress(1, 3, ProgressStage.WAITING_FOR_PHONE)); idle()
        advance(SessionManager.NOT_ANSWERING_MILLIS - 100)
        assertEquals(ProgressStage.WAITING_FOR_PHONE, (active(m).phase as SessionState.Phase.Progress).stage)
        advance(200)
        assertEquals(ProgressStage.PHONE_NOT_ANSWERING, (active(m).phase as SessionState.Phase.Progress).stage)
        assertEquals(DETAIL_PHONE_NOT_ANSWERING, link(m).detail)
        assertEquals(Notice.Kind.PHONE_NOT_ANSWERING, active(m).notice?.kind)
    }

    @Test fun anotherPhoneSwappedOntoTheCableIsOfferedNotTakenForReEnumeration() {
        val first = Intent("first"); val second = Intent("second")
        env.serials = { it?.action?.let { a -> "SERIAL-$a" } }
        val m = manager()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone A", first); idle()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone A", first); idle()
        assertEquals("the same phone re-enumerating is left to the engine", null, m.pendingSwitch.value)
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone B", second); idle()
        assertEquals("iPhone B", m.pendingSwitch.value?.phoneName)
    }

    @Test fun aTryAgainTapDuringTheEnginesOwnRetryDialIsIgnored() {
        // Tablet 2026-12-01 #s10: "not answering" showed as the engine's retry dial began; a tap 1.5 s later
        // restarted the session as that dial's Bluetooth link came up.
        val m = manager()
        m.connect("EE:FF", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE)); idle()
        advance(SessionManager.NOT_ANSWERING_MILLIS - 100)
        carPlay.emit(AdapterEvent.Retrying(1, FailureReason.BLUETOOTH)); idle()
        carPlay.emit(AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE)); idle()
        advance(200)
        assertEquals(Notice.Kind.PHONE_NOT_ANSWERING, active(m).notice?.kind)
        advance(1_500)
        m.retry(); idle()
        assertEquals("the dial is left alone", 1, starts.size)
        advance(SessionManager.RETRY_GRACE_MILLIS)
        m.retry(); idle()
        assertEquals("a later tap restarts", 2, starts.size)
    }

    @Test fun aModuleStereoWaitsForTheModulesOwnPageBeforeSayingNotAnswering() {
        // 2026-11-04: "not answering" at 10 s while the module's cold page took 25 s made the driver tap again.
        env.moduleWait = 30_000L
        val m = manager()
        m.connect("EE:FF", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Progress(1, 6, ProgressStage.WAITING_FOR_PHONE)); idle()
        advance(SessionManager.NOT_ANSWERING_MILLIS + 5_000)
        assertEquals(ProgressStage.WAITING_FOR_PHONE, (active(m).phase as SessionState.Phase.Progress).stage)
        advance(20_000)
        assertEquals(ProgressStage.PHONE_NOT_ANSWERING, (active(m).phase as SessionState.Phase.Progress).stage)
    }

    @Test fun aModuleHandshakeIsNotRestartedAtTheFastPhonesFloor() {
        // 2026-11-04 #s7: the 6 s floor restarted Android Auto while the engine was still repeating its opener over the module.
        val request = SessionRequest(Engine.ANDROID_AUTO, Transport.WIRELESS, "AA:BB", "Pixel")
        repeat(3) { profiles.recordStage(request, WirelessPath.WIFI_DIRECT, ProgressStage.HANDSHAKE, 900) }
        env.moduleWait = 20_000L
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Progress(2, 4, ProgressStage.HANDSHAKE)); idle()
        advance(10_001)
        assertEquals("the driver is still told", Notice.Kind.SLOW, active(m).notice?.kind)
        advance(SessionManager.MODULE_HANDSHAKE_MILLIS - 10_001 - 1)
        assertEquals(1, starts.size)
        advance(2)
        assertEquals(2, starts.size)
    }

    @Test fun aDialLoopCannotHideThatThePhoneIsNotAnswering() {
        // K4.2 / C8: Progress and Retrying every 7.7 s re-armed the 10 s timer forever.
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE)); idle()
        advance(7_700)
        carPlay.emit(AdapterEvent.Retrying(1, FailureReason.BLUETOOTH, "the iPhone did not answer over Bluetooth")); idle()
        advance(2_500)
        assertEquals("still a retry, now with the silent phone named", LinkStage.WAITING, link(m).stage)
        assertEquals(DETAIL_PHONE_NOT_ANSWERING, link(m).detail)
        carPlay.emit(AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE)); idle()
        assertEquals(ProgressStage.PHONE_NOT_ANSWERING, (active(m).phase as SessionState.Phase.Progress).stage)
    }

    @Test fun aRetryKeepsItsRealStepAndReason() {
        // K4.1: Retrying was always drawn as step 2, "Phone answered".
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE)); idle()
        carPlay.emit(AdapterEvent.Retrying(1, FailureReason.BLUETOOTH, "the iPhone did not answer over Bluetooth")); idle()
        assertEquals(1, link(m).step)
        assertEquals("Retrying: the iPhone did not answer over Bluetooth", link(m).detail)
        carPlay.emit(AdapterEvent.Progress(3, 4, ProgressStage.JOINING_WIFI)); idle()
        carPlay.emit(AdapterEvent.Retrying(2, FailureReason.PHONE_NEVER_REACHED_CAR)); idle()
        val retry = active(m).phase as SessionState.Phase.Retrying
        assertEquals(ProgressStage.JOINING_WIFI, retry.stage)
        assertEquals(3, link(m).step)
        assertEquals("Retrying: the iPhone did not connect over the car's Wi-Fi", link(m).detail)
    }

    @Test fun aPictureThatNeverComesIsRetriedThenTheNextPathThenAFailure() {
        // K1 remaining risk: nothing timed out on "Picture".
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Progress(4, 4, ProgressStage.STARTING_PROJECTION)); idle()
        advance(AdaptiveDeadlines.HINT_MILLIS + 1)
        assertEquals("the driver is told before anything is torn down", Notice.Kind.SLOW, active(m).notice?.kind)
        assertEquals(1, starts.size)
        assertEquals("a slow picture is not yet a failed one", 0, env.noPictures)
        advance(10_000)
        assertEquals(listOf("CARPLAY start WIRELESS WIFI_DIRECT", "CARPLAY start WIRELESS WIFI_DIRECT"), starts)
        assertEquals("told before the retry writes its settings (HEVC fallback)", 1, env.noPictures)
        assertEquals(RecoveryAction.RETRY_STEP, active(m).notice?.action)
        assertTrue(active(m).phase.let { it is SessionState.Phase.Retrying || it is SessionState.Phase.Starting })
        carPlay.emit(AdapterEvent.Progress(4, 4, ProgressStage.STARTING_PROJECTION)); idle()
        advance(20_001)
        assertEquals("CARPLAY start WIRELESS CAR_HOTSPOT", starts.last())
        carPlay.emit(AdapterEvent.Progress(4, 4, ProgressStage.STARTING_PROJECTION)); idle()
        advance(20_001)
        assertEquals(4, starts.size)
        carPlay.emit(AdapterEvent.Progress(4, 4, ProgressStage.STARTING_PROJECTION)); idle()
        advance(20_001)
        val failed = m.state.value as SessionState.Failed
        assertEquals(FailureReason.LINK_TOO_WEAK, failed.reason)
        assertEquals(4, starts.size)
        // Every stall is in the phone's record.
        val health = m.health.value.single()
        assertEquals(4, health.attempts)
        assertEquals(0, health.successes)
        assertEquals(AttemptOutcome.STALL_PICTURE, health.lastProblems.first().kind)
    }

    /**
     * #126: Picture = Best sent a size the screen's decoder could not open; every configure failed and
     * the playbook called it a weak link ("check Wi-Fi"). A decoder that keeps failing is the picture's fault.
     */
    @Test fun aPictureTheDecoderKeepsFailingOnFailsAsAPictureProblem() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        val detail = "decoder failed api=29 stage=Config error=IllegalStateException"
        carPlay.emit(AdapterEvent.Progress(4, 4, ProgressStage.STARTING_PROJECTION)); idle()
        repeat(3) { carPlay.emit(AdapterEvent.PictureDecoderFailed(detail)); idle() }
        advance(20_001)
        assertEquals("retried once on the same path", listOf("CARPLAY start WIRELESS WIFI_DIRECT", "CARPLAY start WIRELESS WIFI_DIRECT"), starts)
        carPlay.emit(AdapterEvent.Progress(4, 4, ProgressStage.STARTING_PROJECTION)); idle()
        repeat(3) { carPlay.emit(AdapterEvent.PictureDecoderFailed(detail)); idle() }
        advance(20_001)
        val failed = m.state.value as SessionState.Failed
        assertEquals(FailureReason.PICTURE_DECODER, failed.reason)
        assertEquals("another Wi-Fi path has the same decoder", 2, starts.size)
        assertEquals(LinkProblem.PICTURE_DECODER, failed.toLinkState().problem)
    }

    @Test fun oneDecoderHiccupIsNotAPictureProblem() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Progress(4, 4, ProgressStage.STARTING_PROJECTION)); idle()
        carPlay.emit(AdapterEvent.PictureDecoderFailed("decoder failed stage=Frame")); idle()
        advance(20_001)
        assertEquals(FailureReason.LINK_TOO_WEAK, (active(m).phase as SessionState.Phase.Retrying).reason)
    }

    @Test fun onlyACarPlayPictureStallCountsAsNoPicture() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Progress(3, 4, ProgressStage.JOINING_WIFI)); idle()
        advance(30_001)
        assertEquals("a Wi-Fi stall says nothing about the codec", 0, env.noPictures)
        m.stop(); idle()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Progress(4, 4, ProgressStage.STARTING_PROJECTION)); idle()
        advance(30_001)
        assertEquals("Android Auto has its own codec rule", 0, env.noPictures)
    }

    @Test fun aUsbAndroidAutoHandshakeStallIsReswitchedThenNeedsAReplug() {
        val m = manager()
        m.onUsbPhone(PhoneKind.ANDROID, "S25", null); idle()
        androidAuto.emit(AdapterEvent.Progress(2, 3, ProgressStage.HANDSHAKE)); idle()
        advance(10_001)
        assertEquals("told first", Notice.Kind.SLOW, active(m).notice?.kind)
        advance(2_000)
        assertEquals("the phone may be showing its prompt", listOf(RecoveryAction.NUDGE), androidAuto.recovered)
        advance(12_000)
        assertEquals(listOf(RecoveryAction.NUDGE, RecoveryAction.RESWITCH_USB), androidAuto.recovered)
        assertTrue(m.state.value is SessionState.Active)
        advance(12_000)
        val failed = m.state.value as SessionState.Failed
        assertEquals(FailureReason.USB, failed.reason)
        assertTrue(failed.detail!!.startsWith("unplug the phone and plug it in again"))
    }

    // --- A wired start that is lost once (#97) ---------------------------------------------------

    private val carPlayHooks = FakeCarPlayHooks()
    private fun wiredManager(): SessionManager {
        WiredDrops.clear()
        usbPresent = true
        return SessionManager(mapOf(Engine.CARPLAY to CarPlayAdapter(carPlayHooks), Engine.ANDROID_AUTO to androidAuto), env,
            applySettings = { applied += it }, worker = { it.run() }, profiles = profiles)
            .also { it.onUsbPhone(PhoneKind.IPHONE, "iPhone", Intent()); idle() }
    }
    /** Waits for the failure; the playbook starts the step over once on the way, and [comeUp] is how far it gets then. */
    private fun untilFailed(m: SessionManager, comeUp: () -> Unit): SessionState.Failed {
        comeUp()
        repeat(30) {
            if (m.state.value is SessionState.Failed) return@repeat
            advance(5_000)
            if (carPlayHooks.pendingStops.isNotEmpty() && m.state.value is SessionState.Active) {
                carPlayHooks.finishTeardown(); idle()
                comeUp()
            }
        }
        return m.state.value as SessionState.Failed
    }
    private fun handshake() { carPlayHooks.status(CarPlayStatus.SelectingConfiguration); idle() }
    private fun startSession() { carPlayHooks.status(CarPlayStatus.RunningControl); carPlayHooks.wiredStart!!(); idle() }

    /** The reporter's log: CarPlay asked to start, 8 s without a session, DiPlay's USB reset, back at once, no handshake. */
    @Test fun aWiredStartLostOnceThenStuckInTheHandshakePointsAtTheDrop() {
        val m = wiredManager()
        startSession()
        advance(8_000)
        carPlayHooks.host(HostState.Retrying(1, null, 2_000L,
            CarPlayStatus.Failed("The iPhone did not start CarPlay over USB; its USB was reset"), "r")); idle()
        advance(250)
        carPlayHooks.status(CarPlayStatus.DiscoveringIphone); idle()
        val failed = untilFailed(m, ::handshake)
        assertEquals(FailureReason.USB, failed.reason)
        assertEquals(ProgressStage.HANDSHAKE, failed.stage)
        assertTrue(failed.toLinkState().wiredDrops)

        carPlayHooks.finishTeardown(); idle()
        m.retry(); idle()
        assertFalse("the next try lost nothing: its prompt may be waiting", untilFailed(m, ::handshake).toLinkState().wiredDrops)
        WiredDrops.clear()
    }

    @Test fun aWiredStartWithoutAPictureIsNotADrop() {
        val failed = untilFailed(wiredManager(), ::startSession)
        assertEquals(FailureReason.USB, failed.reason)
        assertEquals(ProgressStage.STARTING_PROJECTION, failed.stage)
        assertFalse(failed.toLinkState().wiredDrops)
    }

    @Test fun aSilentWirelessPhoneIsWokenTwiceThenReportedWithAReason() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE)); idle()
        advance(10_001)
        assertEquals(listOf(RecoveryAction.NUDGE), androidAuto.recovered)
        assertEquals(DETAIL_PHONE_NOT_ANSWERING, link(m).detail)
        advance(SessionManager.WAKE_MILLIS - 100)
        assertEquals("a wake has its full time (#137)", listOf(RecoveryAction.NUDGE), androidAuto.recovered)
        advance(200)
        assertEquals(listOf(RecoveryAction.NUDGE, RecoveryAction.NUDGE), androidAuto.recovered)
        advance(SessionManager.WAKE_MILLIS)
        val failed = m.state.value as SessionState.Failed
        assertEquals(FailureReason.PHONE_DID_NOT_ANSWER, failed.reason)
        assertTrue(failed.detail!!, failed.detail!!.contains("did not answer in 54 s"))
    }

    @Test fun aFailedJoinAfterTwoOtherStallsEndsWithItsOwnReason() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        repeat(2) { carPlay.emit(AdapterEvent.Stalled(FailureReason.PHONE_NEVER_REACHED_CAR, "silent")); idle() }
        carPlay.emit(AdapterEvent.Stalled(FailureReason.PHONE_DID_NOT_JOIN, "not joined")); idle()
        assertEquals(FailureReason.PHONE_DID_NOT_JOIN, (m.state.value as SessionState.Failed).reason)
        assertEquals(3, starts.size)
    }

    @Test fun aJoinThatFailsAfterAnotherStallStillGetsItsOwnFreshStart() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Stalled(FailureReason.PHONE_NEVER_REACHED_CAR, "silent")); idle()
        carPlay.emit(AdapterEvent.Stalled(FailureReason.PHONE_DID_NOT_JOIN, "not joined")); idle()
        assertTrue(m.state.value is SessionState.Active)
        assertEquals(3, starts.size)
        carPlay.emit(AdapterEvent.Stalled(FailureReason.PHONE_DID_NOT_JOIN, "not joined")); idle()
        assertEquals(FailureReason.PHONE_DID_NOT_JOIN, (m.state.value as SessionState.Failed).reason)
    }

    @Test fun anIphoneThatDidNotJoinGetsOneFreshStartThenTheReason() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Stalled(FailureReason.PHONE_DID_NOT_JOIN, "not joined")); idle()
        assertTrue(m.state.value is SessionState.Active)
        assertEquals(2, starts.size)
        carPlay.emit(AdapterEvent.Stalled(FailureReason.PHONE_DID_NOT_JOIN, "not joined")); idle()
        assertEquals(FailureReason.PHONE_DID_NOT_JOIN, (m.state.value as SessionState.Failed).reason)
        assertEquals(2, starts.size)
    }

    @Test fun aPhoneThatConnectedBackBeforeAFailedHandshakeIsNotSaidToHaveNotAnswered() {
        // #109: the phone connected back, the handshake died on this side, the retry heard nothing.
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE)); idle()
        advance(10_001)
        assertEquals(listOf(RecoveryAction.NUDGE), androidAuto.recovered)
        androidAuto.emit(AdapterEvent.Progress(2, 4, ProgressStage.HANDSHAKE)); idle()
        val before = starts.size
        advance(12_001)
        assertEquals("the handshake stall retries the step", before + 1, starts.size)
        repeat(60) { if (m.state.value is SessionState.Active) advance(1_000) }
        val failed = m.state.value as SessionState.Failed
        assertEquals(FailureReason.BLUETOOTH, failed.reason)
        assertEquals(LinkProblem.BLUETOOTH, link(m).problem)
    }

    @Test fun deadlinesFollowThisPhonesOwnTimings() {
        // A phone whose picture always starts in 8 s gets 20 s (2.5 x 8), not the 15 s floor.
        val request = SessionRequest(Engine.CARPLAY, Transport.WIRELESS, "AA:BB", "iPhone")
        repeat(3) { profiles.recordStage(request, WirelessPath.WIFI_DIRECT, ProgressStage.STARTING_PROJECTION, 8_000) }
        assertEquals(20_000, profiles.deadline(request, WirelessPath.WIFI_DIRECT, ProgressStage.STARTING_PROJECTION))
        val fast = SessionRequest(Engine.CARPLAY, Transport.WIRELESS, "CC:DD", "iPhone 2")
        repeat(3) { profiles.recordStage(fast, WirelessPath.WIFI_DIRECT, ProgressStage.STARTING_PROJECTION, 1_000) }
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone 2"); idle()
        carPlay.emit(AdapterEvent.Progress(4, 4, ProgressStage.STARTING_PROJECTION)); idle()
        advance(15_001)
        assertEquals("the fast phone is retried at the 15 s floor", 2, starts.size)
    }

    @Test fun aConnectionTeachesTheProfileItsPhaseTimesAndHealth() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        advance(1_000)
        androidAuto.emit(AdapterEvent.Progress(2, 4, ProgressStage.HANDSHAKE)); idle()
        advance(2_000)
        androidAuto.emit(AdapterEvent.Progress(4, 4, ProgressStage.STARTING_PROJECTION)); idle()
        advance(1_500)
        androidAuto.emit(AdapterEvent.Connected); idle()
        val health = m.health.value.single()
        assertEquals(1, health.successes)
        assertEquals(1f, health.successRate)
        assertEquals("WIFI_DIRECT", health.bestPath)
        val took = health.medianTimeToPictureMillis!!
        assertTrue("about 4.5 s, was $took", took in 4_400..4_700)
        val request = SessionRequest(Engine.ANDROID_AUTO, Transport.WIRELESS, "AA:BB", "Pixel")
        assertEquals(null, profiles.usualMillis(request, WirelessPath.WIFI_DIRECT, ProgressStage.HANDSHAKE))
    }

    @Test fun aSameEnginePlugDuringAWirelessAttemptSwitchesToUsbWithoutAsking() {
        // K14: plugging in is deliberate; asking cost 2.5-3 s and a tap.
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals(null, m.pendingSwitch.value)
        assertEquals(listOf("CARPLAY start WIRELESS WIFI_DIRECT", "CARPLAY start USB null"), starts)
        // Once projecting wirelessly, the driver is still asked.
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals(Transport.USB, m.pendingSwitch.value?.transport)
        // The other engine's phone is always a question.
        m.declineSwitch()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        m.onUsbPhone(PhoneKind.ANDROID, "S25", null); idle()
        assertEquals(Engine.ANDROID_AUTO, m.pendingSwitch.value?.engine)
    }

    @Test fun pathsThatKeepFailingForThisPhoneAreTriedLater() {
        val request = SessionRequest(Engine.ANDROID_AUTO, Transport.WIRELESS, "AA:BB", "Pixel")
        repeat(2) { profiles.recordFailure(request, WirelessPath.WIFI_DIRECT, FailureReason.PHONE_REFUSED_WIFI.name, ProgressStage.JOINING_WIFI, null) }
        // A Bluetooth failure is not the path's fault and changes nothing.
        val other = SessionRequest(Engine.ANDROID_AUTO, Transport.WIRELESS, "CC:DD", "Pixel 2")
        repeat(3) { profiles.recordFailure(other, WirelessPath.WIFI_DIRECT, FailureReason.BLUETOOTH.name, ProgressStage.WAITING_FOR_PHONE, null) }
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals("ANDROID_AUTO start WIRELESS CAR_HOTSPOT", starts.last())
        m.connect("CC:DD", PhoneKind.ANDROID, "Pixel 2"); idle()
        assertEquals("ANDROID_AUTO start WIRELESS WIFI_DIRECT", starts.last())
    }

    @Test fun aBlockedIphoneIsNotPaged() {
        // Issue #20: paging a blocked iPhone woke its Bluetooth, which restarted the blocked session.
        env.warmUpAvailable = true
        problems = { _, _ -> listOf(Problem.BLUETOOTH_OFF) }
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(0, env.warmUps)
        problems = { _, _ -> emptyList() }
        m.retry(); idle()
        assertEquals(1, env.warmUps)
    }

    @Test fun theIphoneIsPagedWithoutHoldingTheEngine() {
        // Plan item 7: the page overlaps the stop and the launch; only DiPlay's dial waits for it
        // (holding the engine cost up to 5.3 s past the stop, tablet 2026-11-04).
        env.warmUpAvailable = true
        androidAuto.stopsAtOnce = false
        val m = manager()
        m.connect("CC:DD", PhoneKind.ANDROID, "Pixel"); idle()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(1, env.warmUps)
        assertEquals("waits for the stop", 1, starts.size)
        androidAuto.completeStop(); idle()
        assertEquals("CARPLAY start WIRELESS WIFI_DIRECT", starts.last())
        // From idle the page still overlaps the projection's launch.
        m.stop(); idle()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(2, env.warmUps)
        assertEquals("CARPLAY start WIRELESS WIFI_DIRECT", starts.last())
        // Android Auto is never paged here.
        m.connect("CC:DD", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals(2, env.warmUps)
    }

    @Test fun eventsFromAnAttemptTheWatchdogReplacedAreIgnored() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Progress(4, 4, ProgressStage.STARTING_PROJECTION)); idle()
        val old = carPlay.listener!!
        advance(20_001)
        assertEquals(2, starts.size)
        old(AdapterEvent.Connected); idle()
        assertTrue(active(m).phase != SessionState.Phase.Connected)
    }

    @Test fun aUsbSessionThatHadAPictureEndsQuicklyWhenUnpluggedWhileRetrying() {
        // K15: a retrying session that once projected used the 3.5 s grace.
        val m = manager()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        carPlay.emit(AdapterEvent.Retrying(1, FailureReason.USB)); idle()
        m.onUsbDetached()
        advance(SessionManager.USB_GONE_CONNECTED_GRACE_MILLIS + 1)
        assertEquals(SessionState.Idle, m.state.value)
    }

    @Test fun aStuckLinkIsRestartedAtOnceTwiceThenThePlaybookDecides() { // tablet 2026-10-20 #s5
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        repeat(2) {
            carPlay.emit(AdapterEvent.Progress(3, 4, ProgressStage.JOINING_WIFI))
            carPlay.emit(AdapterEvent.Stalled(FailureReason.PHONE_NEVER_REACHED_CAR, "stuck")); idle()
        }
        assertEquals(3, starts.size)
        val retrying = (m.state.value as SessionState.Active).phase as SessionState.Phase.Retrying
        assertEquals(ProgressStage.JOINING_WIFI, retrying.stage)
        carPlay.emit(AdapterEvent.Progress(3, 4, ProgressStage.JOINING_WIFI))
        carPlay.emit(AdapterEvent.Stalled(FailureReason.PHONE_NEVER_REACHED_CAR, "stuck")); idle()
        assertEquals(4, starts.size) // the playbook's fresh Wi-Fi Direct
        carPlay.emit(AdapterEvent.Progress(3, 4, ProgressStage.JOINING_WIFI))
        carPlay.emit(AdapterEvent.Stalled(FailureReason.PHONE_NEVER_REACHED_CAR, "stuck")); idle()
        assertEquals(FailureReason.PHONE_NEVER_REACHED_CAR, (m.state.value as SessionState.Failed).reason)
    }

    @Test fun aTurnedScreenRestartsTheSameSessionWithoutAFailure() { // #31
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        androidAuto.emit(AdapterEvent.Restart("the screen turned portrait")); idle()
        assertEquals(listOf("ANDROID_AUTO start WIRELESS WIFI_DIRECT", "ANDROID_AUTO start WIRELESS WIFI_DIRECT"), starts)
        assertEquals(SessionState.Phase.Starting, (m.state.value as SessionState.Active).phase)
        assertEquals(false, env.autoConnectPaused)
        assertTrue("the working Wi-Fi Direct group is kept for the restart", "ANDROID_AUTO stop keep" in log)
    }

    @Test fun onlyABluetoothStageRetryKeepsTheGroupAWifiStageOneGetsAFreshGroup() {
        fun firstStopAfterStall(stage: ProgressStage): String {
            log.clear()
            val m = manager()
            m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
            androidAuto.emit(AdapterEvent.Progress(2, 4, stage)); idle()
            repeat(120) { if (log.none { it.startsWith("ANDROID_AUTO stop") }) advance(1_000) }
            m.stop(); idle()
            return log.first { it.startsWith("ANDROID_AUTO stop") }
        }
        assertEquals("a Bluetooth handshake retry keeps the group", "ANDROID_AUTO stop keep", firstStopAfterStall(ProgressStage.HANDSHAKE))
        assertEquals("a Wi-Fi stage retry gets a fresh group", "ANDROID_AUTO stop", firstStopAfterStall(ProgressStage.JOINING_WIFI))
    }

    @Test fun aWirelessPhoneThatLeftReturnsHome() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        carPlay.emit(AdapterEvent.Ended(byUser = false)); idle()
        assertEquals(SessionState.Idle, m.state.value)
        assertTrue("home" in log)
        assertEquals(false, env.autoConnectPaused) // it may come back by itself
    }

    @Test fun aLostPictureGetsFreshDeadlines() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Progress(4, 4, ProgressStage.STARTING_PROJECTION)); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        advance(120_000)
        androidAuto.emit(AdapterEvent.Retrying(1, FailureReason.LINK_TOO_WEAK)); idle()
        advance(1_000)
        assertTrue("no instant restart from stale timers", m.state.value is SessionState.Active)
        assertEquals(1, starts.size)
    }

    // --- Android Auto on this screen (Self Mode) -------------------------------------------------

    @Test fun selfModeSkipsPreflightAndWirelessPaths() {
        problems = { _, _ -> listOf(Problem.BLUETOOTH_OFF) }
        env.wirelessUnavailable = true
        val m = manager()
        m.startSelf(); idle()
        assertEquals(listOf("ANDROID_AUTO start WIRELESS null"), starts)
        assertTrue(androidAuto.plan!!.selfMode)
        assertEquals(null, (m.state.value as SessionState.Active).path)
        assertEquals("no cable or wireless badge", null, m.state.value.toLinkState().transport)
        // A USB device leaving is not this session's phone.
        m.onUsbDetached(); advance(SessionManager.USB_GONE_GRACE_MILLIS + 1)
        assertTrue(m.state.value is SessionState.Active)
    }

    @Test fun selfModeNeverTearsDownOnAPhaseDeadline() {
        val m = manager()
        m.startSelf(); idle()
        advance(60_000)
        assertEquals("no nudge, retry or next path", emptyList<RecoveryAction>(), androidAuto.recovered)
        assertEquals(1, starts.size)
        assertTrue(m.state.value is SessionState.Active)
        // The whole-attempt backstop still ends it, so it never waits forever.
        advance(AdaptiveDeadlines.bounds(null, Transport.WIRELESS).default)
        assertTrue(m.state.value is SessionState.Failed)
    }

    @Test fun selfModeHeadUnitServerOffFailsWithItsOwnProblem() {
        val m = manager()
        m.startSelf(); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.HEAD_UNIT_SERVER_OFF, "closed")); idle()
        val failed = m.state.value as SessionState.Failed
        assertEquals(LinkProblem.HEAD_UNIT_SERVER_OFF, failed.toLinkState().problem)
        // Try again starts Self Mode again, not a phone session.
        m.retry(); idle()
        assertEquals(2, starts.size)
        assertTrue(androidAuto.plan!!.selfMode)
    }

    @Test fun theHeadUnitServerPathIsNeverTornDownForASlowPhase() {
        paths = listOf(WirelessPath.HEADUNIT_SERVER)
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Stalled(FailureReason.ENGINE, "slow")); idle()
        advance(60_000)
        assertEquals("no nudge, retry or next path", emptyList<RecoveryAction>(), androidAuto.recovered)
        assertEquals("no restart: it would leave the phone's server deaf", 1, starts.size)
        assertTrue(m.state.value is SessionState.Active)
    }

    @Test fun aStuckHeadUnitServerFailsWithItsOwnProblem() {
        val m = manager()
        m.startSelf(); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.HEAD_UNIT_SERVER_STUCK, "silent")); idle()
        assertEquals(LinkProblem.HEAD_UNIT_SERVER_STUCK, (m.state.value as SessionState.Failed).toLinkState().problem)
    }

    @Test fun theLogNamesSelfMode() {
        assertEquals("SELF_MODE", where(null, selfMode = true))
        assertEquals("USB", where(null, selfMode = false))
        assertEquals("HEADUNIT_SERVER", where(WirelessPath.HEADUNIT_SERVER, selfMode = false))
    }

    @Test fun homeDoesNotStartAPhoneBehindADarkScreen() {
        env.screenIsOn = false
        val m = manager()
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        m.onHomeShown(listOf(PhoneOption("AA:BB", "iPhone", PhoneKind.IPHONE, present = true)), "AA:BB"); idle()
        assertTrue(starts.isEmpty())
        env.screenIsOn = true
        m.onHomeShown("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(1, starts.size)
    }

    @Test fun theStallClockWaitsWhileTheEngineScreenWaitsForCarLinkAndStartsWhenItOpens() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE))
        carPlay.emit(AdapterEvent.HostDeferred(true)); idle()
        advance(120_000)
        assertTrue("nothing was asked of the phone yet", m.state.value is SessionState.Active)
        assertTrue(carPlay.recovered.isEmpty())
        assertEquals(null, (m.state.value as SessionState.Active).notice)
        assertTrue(notes.none { "has not answered" in it })
        carPlay.emit(AdapterEvent.HostDeferred(false)); idle()
        advance(5_000)
        assertTrue("the clock restarted when the screen opened", notes.none { "has not answered" in it })
        advance(60_000)
        assertTrue("the phone is blamed only once the screen had its time", notes.any { "has not answered" in it })
    }

    // --- Scenario matrix (docs: /DATA/carlink-ui-concepts/audit/scenario-matrix.md) ------------------

    @Test fun theDriverExitingFromTheCarKeepsAndroidAutoGroupLikeDisconnect() { // Back / exit menu = Disconnect
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        androidAuto.emit(AdapterEvent.Ended(byUser = true)); idle()
        assertTrue("exit keeps the group for a quick reconnect", "ANDROID_AUTO stop driver" in log)
        assertTrue(androidAuto.kept)
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals("no release: the reconnect adopts the kept group", 0, log.count { it == "ANDROID_AUTO stop" })
    }

    @Test fun aPhoneThatLeftDoesNotKeepTheGroupOrPauseAutomaticStarts() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        androidAuto.emit(AdapterEvent.Ended(byUser = false)); idle()
        assertTrue("ANDROID_AUTO stop" in log && "ANDROID_AUTO stop driver" !in log)
        assertFalse(env.autoConnectPaused)
        assertTrue("home" in log)
    }

    @Test fun switchingFromWirelessCarPlayToSameWifiAndroidAutoChecksWifiAgainAfterTheGroupTeardown() {
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        paths = listOf(WirelessPath.SAME_WIFI)
        var reads = 0
        problems = { _, p -> if (p == WirelessPath.SAME_WIFI && ++reads <= 2) listOf(Problem.SAME_WIFI_NOT_JOINED) else emptyList() }
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertTrue("Wi-Fi still settling after CarPlay's Wi-Fi Direct group, not blocked", m.state.value is SessionState.Active)
        advance(600)
        assertEquals("ANDROID_AUTO start WIRELESS SAME_WIFI", starts.last())
    }

    @Test fun aKeptProjectionAfterAProcessRestartIsStoppedBeforeAnyNewStart() { // main process killed under a picture
        carPlay.session = true
        carPlay.orphanProjecting = true
        val m = manager(); idle()
        assertTrue("the running picture is kept at start-up", "CARPLAY stop" !in log)
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle() // FakeAdapter.start throws while a session still runs
        assertEquals(listOf("CARPLAY stop", "CARPLAY start WIRELESS WIFI_DIRECT"), log.filter { "CARPLAY" in it })
    }

    @Test fun automaticStartsLeaveAProjectionKeptAfterAProcessRestartAlone() {
        androidAuto.session = true
        androidAuto.orphanProjecting = true
        val m = manager()
        // Before the check answers (it posts to the main thread), and after.
        m.onBluetoothPhone("AA:BB", PhoneKind.ANDROID, "Pixel")
        idle()
        m.onHomeShown("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertTrue("ANDROID_AUTO stop" !in log)
        assertTrue(starts.isEmpty())
        // Once it has ended by itself, automatic starts work again.
        androidAuto.session = false
        m.onBluetoothPhone("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals(1, starts.size)
    }

    /** The Android phone left and AapService is still up a moment: the iPhone's start must stop it first. */
    @Test fun whatIsLeftOfAKeptProjectionIsStoppedBeforeTheOtherEngineStarts() {
        androidAuto.session = true
        androidAuto.orphanProjecting = true
        val m = manager(); idle()
        androidAuto.keptPictureGone = true
        m.onBluetoothPhone("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(listOf("ANDROID_AUTO stop", "CARPLAY start WIRELESS WIFI_DIRECT"), log.filter { "stop" in it || "start" in it })
    }

    @Test fun aStartDuringTheOrphanCheckStopsTheOtherEnginesProjectionFirst() {
        androidAuto.session = true
        androidAuto.orphanProjecting = true
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(listOf("ANDROID_AUTO stop", "CARPLAY start WIRELESS WIFI_DIRECT"), log.filter { "stop" in it || "start" in it })
    }

    /** The main process restarted under wired Android Auto: its first USB scan reports that very phone. */
    @Test fun theUsbScanAfterARestartLeavesTheKeptProjectionAlone() {
        androidAuto.session = true
        androidAuto.orphanProjecting = true
        val m = manager()
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        assertTrue("$log", log.none { "stop" in it || "start" in it })
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals("the other phone plugged in is the driver's choice", listOf("CARPLAY start USB null"), starts)
    }

    @Test fun anAutomaticStartWaitingForTheOrphanCheckRunsWhenNothingWasKept() {
        androidAuto.session = true
        androidAuto.orphanIdle = true
        val m = manager()
        m.onBluetoothPhone("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals(1, starts.size)
    }

    @Test fun aSettingsChangeWhileTheHotspotIsSwitchedOnDoesNotCancelIt() {
        problems = { _, _ -> listOf(Problem.CAR_HOTSPOT_OFF) }
        env.hotspotAvailable = true
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        m.onSettingsChanged(); idle() // Bluetooth came on meanwhile
        problems = { _, _ -> emptyList() }
        env.hotspotDone!!(true); idle()
        assertEquals("the switch's answer still starts it", 1, starts.size)
    }

    @Test fun aLostPairingCancelsAPendingHotspotStart() {
        problems = { _, _ -> listOf(Problem.CAR_HOTSPOT_OFF) }
        env.hotspotAvailable = true
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        m.onPairingLost("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        problems = { _, _ -> emptyList() }
        env.hotspotDone!!(true); idle()
        assertTrue(starts.isEmpty())
        assertEquals(listOf(Problem.PAIRING_LOST), (m.state.value as SessionState.Blocked).problems)
    }

    @Test fun aUsbDetachLeavesABluetoothPhonesOfferAlone() {
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        m.onBluetoothPhone("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertTrue(m.pendingSwitch.value != null)
        m.onUsbDetached(); advance(10_000)
        assertTrue(m.pendingSwitch.value != null)
    }

    @Test fun aPathSwitchThatEndsBlockedLeavesNoEngineEngaged() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        problems = { _, p -> if (p == WirelessPath.CAR_HOTSPOT) listOf(Problem.CAR_HOTSPOT_DETAILS) else emptyList() }
        androidAuto.emit(AdapterEvent.Failed(FailureReason.PHONE_REFUSED_WIFI)); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        assertEquals("Android Auto's key receivers are off while nothing runs", null, engaged.last())
    }

    @Test fun aUsbAndroidAutoStartReleasesAKeptWirelessGroup() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        m.disconnect(); idle()
        assertTrue(androidAuto.kept)
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        assertFalse(androidAuto.kept)
        assertEquals("ANDROID_AUTO start USB null", starts.last())
    }

    @Test fun disconnectOnAFailureOrAProblemClearsItAndPausesAutomaticStarts() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.BLUETOOTH)); idle()
        assertTrue(m.state.value is SessionState.Failed)
        m.disconnect(); idle()
        assertEquals(SessionState.Idle, m.state.value)
        assertTrue(env.autoConnectPaused)
        m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals("the pause holds", 1, starts.size)
    }

    @Test fun bluetoothTurnedOffMidSessionBlocksThenTurningItOnStartsAgain() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        problems = { _, _ -> listOf(Problem.BLUETOOTH_OFF) }
        androidAuto.emit(AdapterEvent.Failed(FailureReason.BLUETOOTH)); idle()
        advance(11_000)
        assertEquals(listOf(Problem.BLUETOOTH_OFF), (m.state.value as SessionState.Blocked).problems)
        problems = { _, _ -> emptyList() }
        m.onSettingsChanged(); idle()
        assertTrue(m.state.value is SessionState.Active)
        assertEquals(2, starts.size)
    }

    @Test fun aReplugAfterTheMicrophoneSwitchWasFixedStartsTheBlockedUsbPhone() {
        val m = manager()
        problems = { r, _ -> if (r.transport == Transport.USB) listOf(Problem.MIC_PRIVACY) else emptyList() }
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals(listOf(Problem.MIC_PRIVACY), (m.state.value as SessionState.Blocked).problems)
        assertTrue(starts.isEmpty())
        problems = { _, _ -> emptyList() }
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals("CARPLAY start USB null", starts.last())
    }

    @Test fun aWirelessLinkThatDiedForGoodIgnoresABluetoothEventAtOnceButNotAfterAQuietMinute() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        repeat(5) {
            androidAuto.emit(AdapterEvent.Failed(FailureReason.PHONE_DID_NOT_ANSWER)); idle()
            advance(11_000)
        }
        assertTrue(m.state.value is SessionState.Failed)
        val before = starts.size
        m.onBluetoothPhone("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals("the loop guard holds right after the failure", before, starts.size)
        advance(SessionManager.QUIET_AFTER_FAILURE_MILLIS)
        m.onBluetoothPhone("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals("a phone back after a quiet minute gets another go", before + 1, starts.size)
    }

    @Test fun aPhoneThatEndedByItselfButIsStillOnBluetoothKeepsTheGroup() {
        val m = manager()
        env.connected = listOf(PhoneOption("AA:BB", "Pixel", PhoneKind.ANDROID, present = true))
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        androidAuto.emit(AdapterEvent.Ended(byUser = false)); idle()
        assertTrue("ANDROID_AUTO stop driver" in log)
        assertFalse("not a driver pause", env.autoConnectPaused)
    }

    @Test fun aFailureNeverKeepsTheGroup() {
        val m = manager()
        env.connected = listOf(PhoneOption("AA:BB", "Pixel", PhoneKind.ANDROID, present = true))
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Failed(FailureReason.BLUETOOTH)); idle()
        assertTrue("ANDROID_AUTO stop driver" !in log)
    }

    @Test fun aHumanReplugAfterDisconnectStartsButTheEnginesQuickReattachDoesNot() {
        val m = manager()
        usbPresent = true
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        m.disconnect(); idle()
        m.onUsbDetached(); advance(800) // the engine's own re-enumeration
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        assertEquals(1, starts.size)
        advance(1_000)
        m.onUsbDetached(); advance(SessionManager.HUMAN_REPLUG_GAP_MILLIS + 500) // a cable pulled out and put back
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        assertEquals(2, starts.size)
    }

    @Test fun aBlockedPrivacyRequestStartsWhenTheSwitchIsOffAndStaysBlockedWhileItIsOn() {
        val m = manager()
        problems = { r, _ -> if (r.transport == Transport.USB) listOf(Problem.CAMERA_PRIVACY) else emptyList() }
        m.onUsbPhone(PhoneKind.ANDROID, "Pixel", null); idle()
        m.onPrivacyMayHaveChanged(); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        assertTrue(starts.isEmpty())
        problems = { _, _ -> emptyList() }
        m.onPrivacyMayHaveChanged(); idle()
        assertEquals("ANDROID_AUTO start USB null", starts.last())
    }

    @Test fun aWirelessCarPlayDropAfterAPictureIsRetriedWithABackoffButNeverAfterDisconnect() {
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK)); idle()
        assertTrue(m.state.value.let { it is SessionState.Active && it.phase is SessionState.Phase.Retrying })
        assertEquals(1, starts.size)
        advance(10_500)
        assertEquals("restarted after the pause", 2, starts.size)
        assertFalse("CarPlay never keeps a group", log.any { it == "CARPLAY stop keep" })
        carPlay.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK)); idle()
        m.disconnect(); advance(20_000)
        assertEquals("a Disconnect cancels the retry", 2, starts.size)
    }

    @Test fun aWirelessCarPlayThatNeverConnectedIsNotRetriedByTheRecovery() {
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.BLUETOOTH)); idle()
        advance(30_000)
        assertTrue(m.state.value is SessionState.Failed)
        assertEquals(1, starts.size)
    }

    // --- An iPhone still on the cable after a wake or Home (buckydajunior's fork, da52e22) ---------

    @Test fun aFailedWiredIphoneStillPluggedInIsTriedAgainOnlyAfterTheQuietTime() {
        val m = manager()
        usbPresent = true
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.USB)); idle()
        assertTrue(m.state.value is SessionState.Failed)
        m.onUsbPhoneStillPlugged(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals("Home reappears right after a failure: no retry then", 1, starts.size)
        advance(SessionManager.QUIET_AFTER_FAILURE_MILLIS + 1)
        m.onUsbPhoneStillPlugged(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals(2, starts.size)
        m.onUsbPhoneStillPlugged(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals("never during a session", 2, starts.size)
    }

    @Test fun aStillPluggedIphoneWaitsOutTheEndCooldownAndNeverOverridesTheDriver() {
        val m = manager()
        usbPresent = true
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        carPlay.emit(AdapterEvent.Ended(byUser = false)); idle()
        m.onUsbPhoneStillPlugged(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals(1, starts.size)
        advance(SessionManager.HOME_AUTO_START_COOLDOWN_MILLIS + 1)
        env.autoConnectPaused = true // the driver's Disconnect
        m.onUsbPhoneStillPlugged(PhoneKind.IPHONE, "iPhone", null); idle()
        env.autoConnectPaused = false
        env.autoConnectUsb = false
        m.onUsbPhoneStillPlugged(PhoneKind.IPHONE, "iPhone", null); idle()
        env.autoConnectUsb = true
        m.onUsbPhoneStillPlugged(PhoneKind.ANDROID, "Pixel", null); idle()
        assertEquals("paused, USB start off, or not an iPhone", 1, starts.size)
        m.onUsbPhoneStillPlugged(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals(2, starts.size)
    }

    @Test fun aBlockedWiredStartIsNotRetriedByAWakeOrHome() {
        val m = manager()
        problems = { r, _ -> if (r.transport == Transport.USB) listOf(Problem.CAMERA_PRIVACY) else emptyList() }
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        advance(SessionManager.HOME_AUTO_START_COOLDOWN_MILLIS + 1)
        m.onUsbPhoneStillPlugged(PhoneKind.IPHONE, "iPhone", null); idle()
        assertTrue(m.state.value is SessionState.Blocked)
        assertTrue(starts.isEmpty())
    }

    // --- A phone that comes back while its projecting session ends (buckydajunior's fork, 20b68f3) ---

    private fun projectingWiredIphone(m: SessionManager, attach: Intent? = null) {
        usbPresent = true
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", attach); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
    }

    @Test fun aPhoneReattachedBeforeItsProjectingSessionEndedIsStartedOnceOnItsNewNode() {
        val m = manager()
        projectingWiredIphone(m)
        usbPresent = false; m.onUsbDetached() // the cable is pulled
        usbPresent = true
        val back = Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED)
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", back); idle() // back within the grace: taken as a re-attach
        carPlay.emit(AdapterEvent.Ended(byUser = false)); idle()
        assertEquals(2, starts.size)
        assertTrue("the new node, not the old one", carPlay.plan?.usbAttach === back)
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle() // the old session's stop re-enumerates it
        carPlay.emit(AdapterEvent.Ended(byUser = false)); idle()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals("once: a session that ends by itself keeps the re-enumeration guard", 2, starts.size)
    }

    @Test fun aPhoneListedAgainWhenItsSessionEndedAfterTheCableLeftStartsOnItsAttach() {
        val m = manager()
        projectingWiredIphone(m)
        usbPresent = false; m.onUsbDetached()
        usbPresent = true // replugged; its attach is still waiting for the system's dispatch
        carPlay.emit(AdapterEvent.Ended(byUser = false)); idle()
        assertEquals(1, starts.size)
        advance(500)
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals("not turned away as re-enumeration", 2, starts.size)
    }

    @Test fun theDriversExitOrAnotherDevicesUnplugKeepTheReenumerationGuard() {
        val m = manager()
        projectingWiredIphone(m)
        usbPresent = false; m.onUsbDetached()
        usbPresent = true
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        carPlay.emit(AdapterEvent.Ended(byUser = true)); idle()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals("the driver ended it", 1, starts.size)

        val n = manager()
        projectingWiredIphone(n)
        n.onUsbDetached() // a USB stick: the phone stays listed
        carPlay.emit(AdapterEvent.Ended(byUser = false)); idle()
        n.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        assertEquals(2, starts.size)
    }

    @Test fun aReattachWhileConnectingIsTheEnginesAndAFailureThenDoesNotRestart() {
        val m = manager()
        usbPresent = true
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        usbPresent = false; m.onUsbDetached() // CarPlay's configuration switch
        usbPresent = true
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.USB)); idle()
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", null); idle()
        assertTrue(m.state.value is SessionState.Failed)
        assertEquals(1, starts.size)
    }

    @Test fun aPhoneThatCameBackIsStartedAfterAFailedSessionsStopCompletes() { // DP F14
        val m = manager()
        projectingWiredIphone(m)
        carPlay.stopsAtOnce = false
        usbPresent = false; m.onUsbDetached()
        usbPresent = true
        val back = Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED)
        m.onUsbPhone(PhoneKind.IPHONE, "iPhone", back); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.USB)); idle()
        assertEquals("not before the old stop completed", 1, starts.size)
        carPlay.completeStop(); idle()
        assertEquals(2, starts.size)
        assertTrue(carPlay.plan?.usbAttach === back)
    }

    // --- The wrong kind of phone (2026-12-23: a Galaxy stored as an iPhone) -----------------------

    private fun android(strong: Boolean = true, explicit: Boolean = false): (Engine) -> KindEvidence.WrongType? =
        { if (it == Engine.CARPLAY) KindEvidence.WrongType(PhoneKind.ANDROID, strong, explicit, "services show Android Auto") else null }

    private fun failCarPlay(m: SessionManager, reason: FailureReason = FailureReason.BLUETOOTH): SessionState {
        m.connect("AA:BB", PhoneKind.IPHONE, "S25"); idle()
        carPlay.emit(AdapterEvent.Failed(reason, "RFCOMM failed")); idle()
        return m.state.value
    }

    @Test fun aGuessedTypeIsCorrectedAtTheFirstMissAndTheRightEngineStarts() {
        env.wrong = android()
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "S25"); idle()
        carPlay.emit(AdapterEvent.Retrying(1, FailureReason.BLUETOOTH)); idle()
        assertEquals(listOf("CARPLAY start WIRELESS WIFI_DIRECT", "ANDROID_AUTO start WIRELESS WIFI_DIRECT"), starts)
        val link = m.state.value.toLinkState()
        assertEquals(Engine.ANDROID_AUTO, link.engine)
        assertEquals("AA:BB", link.phoneAddress)
        assertEquals(LinkNoticeKind.TYPE_CORRECTED, link.notice?.kind)
        androidAuto.emit(AdapterEvent.Connected); idle()
        assertEquals("AA:BB" to PhoneKind.ANDROID, rememberedKinds.last())
        assertEquals(null, m.state.value.toLinkState().notice)
    }

    @Test fun itSwitchesOnlyOnce() {
        env.wrong = { KindEvidence.WrongType(if (it == Engine.CARPLAY) PhoneKind.ANDROID else PhoneKind.IPHONE, true, false, "x") }
        val m = manager()
        failCarPlay(m)
        androidAuto.emit(AdapterEvent.Failed(FailureReason.PHONE_DID_NOT_ANSWER, null)); idle()
        assertEquals(2, starts.size)
        assertEquals(LinkProblem.WRONG_PHONE_TYPE, m.state.value.toLinkState().problem)
    }

    @Test fun againstTheDriversChoiceTheFixIsOfferedAtOnceAndNothingLoops() {
        env.wrong = android(explicit = true)
        val m = manager()
        m.connect("AA:BB", PhoneKind.IPHONE, "S25"); idle()
        carPlay.emit(AdapterEvent.Retrying(1, FailureReason.BLUETOOTH)); idle()
        val link = m.state.value.toLinkState()
        assertEquals(LinkProblem.WRONG_PHONE_TYPE, link.problem)
        assertEquals(PhoneKind.ANDROID, link.likelyKind)
        assertFalse(carPlay.session)
        m.onBluetoothPhone("aa:bb", PhoneKind.IPHONE, "S25"); idle()
        assertEquals("its Bluetooth coming back does not start CarPlay again", 1, starts.size)
        m.onBluetoothPhone("aa:bb", PhoneKind.ANDROID, "S25"); idle()
        assertEquals("with the type changed it connects", 2, starts.size)
    }

    @Test fun aSilentPhoneOfTheOtherKindIsNamedAtTheFirstDeadline() {
        env.wrong = { KindEvidence.WrongType(PhoneKind.IPHONE, strong = true, explicit = true, "services show iAP2") }
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "iPhone"); idle()
        androidAuto.emit(AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE)); idle()
        advance(10_001)
        val link = m.state.value.toLinkState()
        assertEquals(LinkProblem.WRONG_PHONE_TYPE, link.problem)
        assertEquals(PhoneKind.IPHONE, link.likelyKind)
        assertEquals("no pointless second call", emptyList<RecoveryAction>(), androidAuto.recovered)
        assertFalse(androidAuto.session)
        advance(60_000)
        assertEquals(1, starts.size)
    }

    @Test fun aPhoneThatAnsweredBeforeKeepsItsRoundsWhateverItLooksLike() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        env.wrong = { KindEvidence.WrongType(PhoneKind.IPHONE, strong = true, explicit = true, "services show iAP2") }
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Sara"); idle()
        androidAuto.emit(AdapterEvent.Progress(2, 4, ProgressStage.HANDSHAKE)); idle()
        val before = starts.size
        repeat(60) { if (starts.size == before) advance(1_000) }
        assertEquals("the handshake stall retries the step", before + 1, starts.size)
        androidAuto.emit(AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE)); idle()
        advance(10_001)
        assertTrue("still trying", m.state.value is SessionState.Active)
    }

    @Test fun tappingAPhoneThatIsNotAnsweringStartsANewTry() {
        val m = manager()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE)); idle()
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals("a second tap right away changes nothing", 1, starts.size)
        advance(10_001)
        advance(4_000)
        m.connect("AA:BB", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals(2, starts.size)
    }

    @Test fun weakEvidenceKeepsTheFailureAndNamesTheLikelyKind() {
        env.wrong = android(strong = false)
        val m = manager()
        val link = failCarPlay(m).toLinkState()
        assertEquals(LinkProblem.BLUETOOTH, link.problem)
        assertEquals(PhoneKind.ANDROID, link.likelyKind)
        assertEquals(1, link.bluetoothFailures)
    }

    @Test fun servicesReadAfterTheFailureDecideAgain() {
        val m = manager()
        failCarPlay(m)
        env.wrong = android(explicit = true)
        env.servicesRead!!(); idle()
        assertEquals(LinkProblem.WRONG_PHONE_TYPE, m.state.value.toLinkState().problem)
        env.wrong = { null }
        failCarPlay(m)
        env.wrong = android()
        env.servicesRead!!(); idle()
        assertEquals(Engine.ANDROID_AUTO, m.state.value.engine)
        // A late answer for a failure no longer on screen changes nothing.
        m.disconnect(); idle()
        env.servicesRead!!(); idle()
        assertEquals(SessionState.Idle, m.state.value)
    }

    @Test fun otherFailuresAndPhonesThatConnectedAreNotQuestioned() {
        env.wrong = android()
        val m = manager()
        paths = listOf(WirelessPath.WIFI_DIRECT)
        assertEquals(LinkProblem.PHONE_NEVER_REACHED_CAR, failCarPlay(m, FailureReason.PHONE_NEVER_REACHED_CAR).toLinkState().problem)
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        carPlay.emit(AdapterEvent.Retrying(1, FailureReason.BLUETOOTH)); idle()
        assertEquals(Engine.CARPLAY, m.state.value.engine)
        assertTrue(m.state.value.isActive)
    }

    @Test fun missesInARowAreCountedPerPhoneUntilItConnects() {
        val m = manager()
        assertEquals(1, failCarPlay(m).toLinkState().bluetoothFailures)
        assertEquals(2, failCarPlay(m, FailureReason.PHONE_DID_NOT_ANSWER).toLinkState().bluetoothFailures)
        m.connect("AA:BB", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Connected); idle()
        m.disconnect(); idle()
        assertEquals(1, failCarPlay(m).toLinkState().bluetoothFailures)
    }

    /** Reading its services brings the phone's Bluetooth link up, which must not start the failed session again and again (#20). */
    @Test fun readingThePhonesServicesAfterAFailureDoesNotStartItAgain() {
        val m = manager()
        failCarPlay(m)
        assertTrue(env.servicesRead != null)
        m.onBluetoothPhone("aa:bb", PhoneKind.IPHONE, "S25"); idle()
        assertEquals("the link our own query brought up", 1, starts.size)
        env.servicesRead!!(); idle()
        m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "S25"); idle()
        assertEquals("the answer's own event", 1, starts.size)
        assertTrue(m.state.value is SessionState.Failed)
        advance(SessionManager.SERVICES_GRACE_MILLIS)
        m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "S25"); idle()
        assertEquals("later the phone itself came back", 2, starts.size)
    }

    @Test fun backDuringTheServiceReadStaysBack() {
        val m = manager()
        failCarPlay(m)
        m.dismissFailure(); idle()
        for (kind in listOf(PhoneKind.IPHONE, PhoneKind.ANDROID)) m.onBluetoothPhone("AA:BB", kind, "S25")
        env.wrong = android()
        env.servicesRead!!(); idle()
        m.onBluetoothPhone("AA:BB", PhoneKind.ANDROID, "S25"); idle()
        assertEquals(1, starts.size)
        assertEquals(SessionState.Idle, m.state.value)
    }

    @Test fun theServiceReadHoldsBackOnlyThatPhoneAndNeverTheDriver() {
        val m = manager()
        failCarPlay(m)
        m.onBluetoothPhone("CC:DD", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals("another phone reached the car", 2, starts.size)
        androidAuto.emit(AdapterEvent.Failed(FailureReason.PHONE_NEVER_REACHED_CAR, null)); idle()
        failCarPlay(m)
        val before = starts.size
        m.retry(); idle()
        assertEquals("Try again", before + 1, starts.size)
        // A query that never ends stops counting after its longest time.
        carPlay.emit(AdapterEvent.Failed(FailureReason.BLUETOOTH, null)); idle()
        m.dismissFailure(); idle()
        advance(SessionManager.SERVICES_WAIT_MILLIS + SessionManager.SERVICES_GRACE_MILLIS)
        m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "S25"); idle()
        assertEquals(before + 2, starts.size)
    }

    /** A phone whose type is proven is not asked, so its coming back is always the phone itself. */
    @Test fun withoutAServiceReadAReturningPhoneStartsAtOnce() {
        env.readsServices = false
        val m = manager()
        failCarPlay(m)
        m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "S25"); idle()
        assertEquals(2, starts.size)
    }

    /** Its Bluetooth was off; the driver turns it on while its services are being read, and Android reports the link only once. */
    @Test fun aPhoneThatCameBackDuringTheServiceReadStartsOnceWhenTheReadEnds() {
        val m = manager()
        failCarPlay(m)
        m.onBluetoothPhone("aa:bb", PhoneKind.IPHONE, "S25"); idle()
        env.linkedNow = true
        env.servicesRead!!(); idle()
        assertEquals("not before the read has ended", 1, starts.size)
        advance(SessionManager.SERVICES_GRACE_MILLIS)
        assertEquals(2, starts.size)
        // The link may just as well be the query's own: a phone that fails again gets no further start by itself.
        repeat(3) {
            carPlay.emit(AdapterEvent.Failed(FailureReason.BLUETOOTH, null)); idle()
            m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "S25"); idle()
            env.servicesRead!!(); idle()
            advance(SessionManager.SERVICES_WAIT_MILLIS + SessionManager.SERVICES_GRACE_MILLIS)
            assertEquals("round $it", 2 + it, starts.size)
            m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "S25"); idle() // a new link after the read: the phone itself
            assertEquals("round $it", 3 + it, starts.size)
        }
        carPlay.emit(AdapterEvent.Failed(FailureReason.BLUETOOTH, null)); idle()
        val before = starts.size
        m.retry(); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.BLUETOOTH, null)); idle()
        m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "S25"); idle()
        advance(SessionManager.SERVICES_WAIT_MILLIS + SessionManager.SERVICES_GRACE_MILLIS)
        assertEquals("the driver's own try allows one again, also when no answer came", before + 2, starts.size)
    }

    @Test fun aLinkDuringTheServiceReadStartsNothingWhenItIsGoneOrTheDriverLeft() {
        fun afterRead(m: SessionManager, during: () -> Unit): Int {
            failCarPlay(m)
            val before = starts.size
            m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "S25"); idle()
            env.linkedNow = true
            during(); idle()
            env.servicesRead!!(); idle()
            advance(SessionManager.SERVICES_WAIT_MILLIS + SessionManager.SERVICES_GRACE_MILLIS)
            return starts.size - before
        }
        val m = manager()
        assertEquals("link gone", 0, afterRead(m) { env.linkedNow = false })
        assertEquals("Back", 0, afterRead(m) { m.dismissFailure() })
        assertEquals("paused", 0, afterRead(m) { env.autoConnectPaused = true })
        assertEquals("the driver decides", 0, afterRead(m) { env.wrong = android(explicit = true) })
        env.wrong = { null }
        assertEquals("nothing in the way", 1, afterRead(m) {})
    }

    /** uptimeMillis stands still while the stereo sleeps: the next drive's first link would still have been ignored. */
    @Test fun theServiceReadIsOverAfterTheStereoSlept() {
        val m = manager()
        failCarPlay(m)
        m.dismissFailure(); idle()
        org.robolectric.shadows.ShadowSystemClock.simulateDeepSleep(Duration.ofHours(8))
        m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "S25"); idle()
        assertEquals(2, starts.size)
    }

    @Test fun anotherPhonesStartDoesNotEndTheServiceRead() {
        paths = listOf(WirelessPath.WIFI_DIRECT)
        val m = manager()
        failCarPlay(m)
        m.onBluetoothPhone("CC:DD", PhoneKind.ANDROID, "Pixel"); idle()
        assertEquals(2, starts.size)
        androidAuto.emit(AdapterEvent.Failed(FailureReason.PHONE_NEVER_REACHED_CAR, null)); idle()
        m.dismissFailure(); idle()
        m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "S25"); idle()
        assertEquals("still the query's own link", 2, starts.size)
    }

    @Test fun aLinkHeldBackWhileAnotherPhoneConnectsIsOfferedAfterwards() {
        val m = manager()
        failCarPlay(m)
        m.onBluetoothPhone("CC:DD", PhoneKind.ANDROID, "Pixel"); idle()
        androidAuto.emit(AdapterEvent.Connected); idle()
        m.onBluetoothPhone("AA:BB", PhoneKind.IPHONE, "S25"); idle()
        assertEquals(null, m.pendingSwitch.value)
        env.linkedNow = true
        env.servicesRead!!(); idle()
        advance(SessionManager.SERVICES_GRACE_MILLIS)
        assertEquals("AA:BB", m.pendingSwitch.value?.phoneAddress)
        assertEquals("never taken over", 2, starts.size)
    }

    @Test fun aForgottenPhoneStartsWithoutItsMisses() {
        val m = manager()
        failCarPlay(m)
        assertEquals(2, failCarPlay(m).toLinkState().bluetoothFailures)
        m.forgetPhone("aa:bb")
        assertEquals(1, failCarPlay(m).toLinkState().bluetoothFailures)
    }

    // --- Wi-Fi Direct for one attempt ----------------------------------------------------------

    /** Same Wi-Fi is the driver's choice, it failed, and they tapped "Use Wi-Fi Direct once". */
    private fun directOnce(): SessionManager {
        paths = listOf(WirelessPath.SAME_WIFI)
        problems = { _, _ -> if (wifiOn) emptyList() else listOf(Problem.WIFI_OFF) }
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_NEVER_REACHED_CAR, "no TCP")); idle()
        m.connectDirectOnce(); idle()
        return m
    }
    private val lastPath get() = applied.last().path

    @Test fun wifiDirectOnceIsForThatAttemptAndSaysSo() {
        val m = directOnce()
        assertEquals(WirelessPath.WIFI_DIRECT, lastPath)
        assertTrue(m.state.value.toLinkState().directOnce)
        carPlay.emit(AdapterEvent.Connected); idle()
        assertTrue(m.state.value.toLinkState().directOnce)
        m.disconnect(); idle()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals("the next connection takes the driver's own choice", WirelessPath.SAME_WIFI, lastPath)
        assertFalse(m.state.value.toLinkState().directOnce)
    }

    @Test fun carLinksOwnRetriesKeepWifiDirectOnce() {
        val m = directOnce()
        carPlay.emit(AdapterEvent.Stalled(FailureReason.PHONE_NEVER_REACHED_CAR, "stuck")); idle()
        assertEquals(WirelessPath.WIFI_DIRECT, lastPath)
        carPlay.emit(AdapterEvent.Connected); idle()
        val before = applied.size
        carPlay.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, "dropped")); idle()
        advance(11_000)
        assertEquals(before + 1, applied.size)
        assertEquals("the recovery while driving", WirelessPath.WIFI_DIRECT, lastPath)
        wifiOn = false; m.onWifiOff(); idle(); advance(5_000)
        wifiOn = true; m.onWifiOn(); advance(SessionManager.NETWORK_SETTLE_MILLIS); idle()
        assertEquals("Wi-Fi was off for a moment", WirelessPath.WIFI_DIRECT, lastPath)
        assertEquals(before + 2, applied.size)
    }

    @Test fun aStartWaitingForAFixKeepsWifiDirectOnce() {
        wifiOn = false
        paths = listOf(WirelessPath.SAME_WIFI)
        problems = { _, path -> if (path == WirelessPath.SAME_WIFI) listOf(Problem.SAME_WIFI_DETAILS) else if (wifiOn) emptyList() else listOf(Problem.WIFI_OFF) }
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        m.connectDirectOnce(); idle()
        assertEquals(listOf(Problem.WIFI_OFF), (m.state.value as SessionState.Blocked).problems)
        wifiOn = true
        m.retry(); idle()
        assertEquals(WirelessPath.WIFI_DIRECT, lastPath)
    }

    /** Stereos that switch Wi-Fi off with the ignition hold the session and start it again the next morning (#167). */
    @Test fun wifiDirectOnceDoesNotReachTheNextDrive() {
        val m = directOnce()
        carPlay.emit(AdapterEvent.Connected); idle()
        wifiOn = false; m.onWifiOff(); idle()
        advance(SessionManager.SAME_DRIVE_MILLIS + 1_000)
        wifiOn = true; m.onWifiOn(); advance(SessionManager.NETWORK_SETTLE_MILLIS); idle()
        assertEquals(WirelessPath.SAME_WIFI, lastPath)
        assertFalse(m.state.value.toLinkState().directOnce)
    }

    @Test fun wifiDirectOnceEndsWhenTheStereoSlept() {
        val m = directOnce()
        carPlay.emit(AdapterEvent.Connected); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.LINK_TOO_WEAK, "dropped")); idle()
        sleptMillis += 8 * 3_600_000L // the recovery's 10 s stand still in deep sleep
        advance(11_000)
        assertEquals(WirelessPath.SAME_WIFI, lastPath)
        val failed = directOnce()
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_REFUSED_WIFI, "no")); idle()
        sleptMillis += 8 * 3_600_000L
        failed.connectDirectOnce(); idle()
        assertEquals("\"Try Wi-Fi Direct again\" on yesterday's failure is a new choice", WirelessPath.WIFI_DIRECT, lastPath)
    }

    @Test fun yesterdaysFailureTriedAgainWithoutThatButtonTakesTheDriversChoice() {
        val m = directOnce()
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_REFUSED_WIFI, "no")); idle()
        sleptMillis += 8 * 3_600_000L
        m.retry(); idle()
        assertEquals(WirelessPath.SAME_WIFI, lastPath)
    }

    /** Some stereos switch the Wi-Fi client off while their own hotspot runs: that time is before the driver's choice. */
    @Test fun wifiDirectOnceCountsTheTimeWithoutWifiFromTheTap() {
        paths = listOf(WirelessPath.CAR_HOTSPOT)
        problems = { _, path -> if (path == WirelessPath.WIFI_DIRECT && !wifiOn) listOf(Problem.WIFI_OFF) else emptyList() }
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_NEVER_REACHED_CAR, "no TCP")); idle()
        wifiOn = false; m.onWifiOff(); idle()
        advance(SessionManager.SAME_DRIVE_MILLIS + 1_000)
        m.connectDirectOnce(); idle()
        assertEquals(listOf(Problem.WIFI_OFF), (m.state.value as SessionState.Blocked).problems)
        advance(5_000)
        wifiOn = true; m.onWifiOn(); advance(SessionManager.NETWORK_SETTLE_MILLIS); idle()
        assertEquals(WirelessPath.WIFI_DIRECT, lastPath)
        assertTrue(m.state.value.toLinkState().directOnce)
    }

    @Test fun aFailureNamesEveryPathThatWasTried() {
        paths = listOf(WirelessPath.WIFI_DIRECT, WirelessPath.CAR_HOTSPOT)
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_NEVER_REACHED_CAR, "no")); idle()
        assertEquals(WirelessPath.CAR_HOTSPOT, lastPath)
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_NEVER_REACHED_CAR, "no")); idle()
        assertEquals(paths, m.state.value.toLinkState().tried)
    }

    @Test fun aBlockedSecondPathNamesTheOneTriedBeforeIt() {
        paths = listOf(WirelessPath.WIFI_DIRECT, WirelessPath.CAR_HOTSPOT)
        problems = { _, path -> if (path == WirelessPath.CAR_HOTSPOT) listOf(Problem.CAR_HOTSPOT_DETAILS) else emptyList() }
        val m = manager()
        m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(WirelessPath.WIFI_DIRECT, lastPath)
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_NEVER_REACHED_CAR, "no")); idle()
        assertTrue("${m.state.value}", m.state.value is SessionState.Blocked)
        assertEquals(listOf(WirelessPath.WIFI_DIRECT), m.state.value.toLinkState().tried)
    }

    @Test fun newWifiDetailsDoNotStartAFailedCableConnectionAgain() {
        val m = manager()
        m.connect(null, PhoneKind.IPHONE, null, Transport.USB); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.USB, "gone")); idle()
        val before = applied.size
        m.onWifiDetailsSaved(); idle()
        assertEquals(before, applied.size)
        assertTrue(m.state.value is SessionState.Failed)
    }

    @Test fun newWifiDetailsStartAFailedWirelessConnectionAgainTheUsualWay() {
        val m = directOnce()
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_REFUSED_WIFI, "no")); idle()
        m.onWifiDetailsSaved(); idle()
        assertEquals(WirelessPath.SAME_WIFI, lastPath)
        assertFalse(m.state.value.toLinkState().directOnce)
    }

    @Test fun afterWifiDirectOnceFailedTheDriverChoosesAgain() {
        val m = directOnce()
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_REFUSED_WIFI, "no")); idle()
        assertTrue("the failure says which attempt it was", m.state.value.toLinkState().directOnce)
        m.retry(); idle()
        assertEquals("Try Wi-Fi Direct again", WirelessPath.WIFI_DIRECT, lastPath)
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_REFUSED_WIFI, "no")); idle()
        m.retryUsualWay(); idle()
        assertEquals("Go back to Same Wi-Fi", WirelessPath.SAME_WIFI, lastPath)
    }

    @Test fun aPhoneThatComesBackByItselfTakesTheDriversChoice() {
        val m = directOnce()
        carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_REFUSED_WIFI, "no")); idle()
        m.onBluetoothPhone("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
        assertEquals(WirelessPath.SAME_WIFI, lastPath)
    }

    @Test fun aNewConnectionTypeEndsWifiDirectOnce() {
        val m = directOnce()
        carPlay.emit(AdapterEvent.Connected); idle()
        wifiOn = false; m.onWifiOff(); idle()
        paths = listOf(WirelessPath.CAR_HOTSPOT)
        wifiOn = true; m.onSettingsChanged(connectionType = true); idle()
        assertEquals(WirelessPath.CAR_HOTSPOT, lastPath)
    }

    @Test fun wifiDirectOnceIsNotRememberedAsTheWayThatWorks() {
        val m = directOnce()
        carPlay.emit(AdapterEvent.Connected); idle()
        assertEquals(emptyList<Pair<String, WirelessPath>>(), remembered)
        assertEquals("its pairing and Wi-Fi Direct itself are still proven", listOf("CC:DD" to WirelessPath.WIFI_DIRECT), rememberedOnce)
        // Two good tries would otherwise put Wi-Fi Direct first for Automatic.
        repeat(3) {
            m.disconnect(); idle()
            m.connect("CC:DD", PhoneKind.IPHONE, "iPhone"); idle()
            carPlay.emit(AdapterEvent.Failed(FailureReason.PHONE_NEVER_REACHED_CAR, "no")); idle()
            m.connectDirectOnce(); idle()
            carPlay.emit(AdapterEvent.Connected); idle()
        }
        val automatic = listOf(WirelessPath.CAR_HOTSPOT, WirelessPath.WIFI_DIRECT)
        assertEquals(automatic, profiles.rankPaths(SessionRequest(Engine.CARPLAY, Transport.WIRELESS, "CC:DD", "iPhone"), automatic))
    }

    @Test fun wifiDirectOnceNeedsAFailedWirelessStart() {
        val m = manager()
        m.connectDirectOnce(); idle()
        assertEquals(SessionState.Idle, m.state.value)
        m.connect(null, PhoneKind.IPHONE, null, Transport.USB); idle()
        carPlay.emit(AdapterEvent.Failed(FailureReason.USB, "gone")); idle()
        val before = applied.size
        m.connectDirectOnce(); idle()
        assertEquals("a cable has no Wi-Fi Direct", before, applied.size)
    }
}
