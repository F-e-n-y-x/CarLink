package com.carlink.core.connection

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import com.andrerinas.openheadunit.HostIntegration.EngineEvent
import com.carlink.core.connection.aa.AaProtocol as P
import com.carlink.core.connection.aa.AaSessionTracker
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.settings.VehicleProfile
import com.carlink.core.settings.WirelessPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** [AndroidAutoAdapter] against simulated ":aa" broadcasts; commands are recorded, not run. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AndroidAutoAdapterTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val commands = mutableListOf<Intent>()
    private val events = mutableListOf<AdapterEvent>()
    private var alive = false
    private val adapters = mutableListOf<AndroidAutoAdapter>()

    private fun adapter(profile: VehicleProfile = VehicleProfile.GENERIC) = AndroidAutoAdapter(
        app, { profile }, { commands += it }, { alive }, SystemClock::elapsedRealtime,
        AaSessionTracker.Limits(), stopTimeoutMillis = 20_000, removeLeftoverGroup = { done -> groupRemovals++; done() },
    ).also { adapters += it }

    private var groupRemovals = 0

    @After fun release() = adapters.forEach { it.release() }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun advance(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
    private fun command(i: Intent) = i.getStringExtra(P.EXTRA_COMMAND)

    private fun wirelessPlan() = SessionPlan(Engine.ANDROID_AUTO, Transport.WIRELESS, WirelessPath.WIFI_DIRECT,
        "AA:BB:CC:DD:EE:FF", "Pixel 9")

    private fun state(connection: String, running: Boolean = true, firstFrame: Boolean = false, pid: Int = 100) {
        app.sendBroadcast(Intent(P.ACTION_STATE).setPackage(app.packageName)
            .putExtra(P.EXTRA_CONNECTION, connection).putExtra(P.EXTRA_SERVICE_RUNNING, running)
            .putExtra(P.EXTRA_FIRST_FRAME, firstFrame).putExtra(P.EXTRA_PID, pid))
        idle()
    }

    private fun event(kind: String, detail: String? = null) {
        app.sendBroadcast(Intent(P.ACTION_EVENT).setPackage(app.packageName)
            .putExtra(P.EXTRA_KIND, kind).putExtra(P.EXTRA_DETAIL, detail))
        idle()
    }

    private fun stopped(token: Long, group: Boolean? = true) {
        app.sendBroadcast(Intent(P.ACTION_STOPPED).setPackage(app.packageName)
            .putExtra(P.EXTRA_TOKEN, token).putExtra(P.EXTRA_SERVICE_STOPPED, true)
            .apply { if (group != null) putExtra(P.EXTRA_GROUP_RELEASED, group) })
        idle()
    }

    private fun started(profile: VehicleProfile = VehicleProfile.GENERIC) = adapter(profile).also {
        alive = true
        it.start(wirelessPlan()) { e -> events += e }
        idle()
    }

    /** A hint sent in ":aa" reaches the app's host, session or not, and is no event of the session. */
    @Test fun anEngineHintReachesTheHost() {
        val hints = mutableListOf<String>()
        val installed = CarLinkCore::class.java.getDeclaredField("installed").apply { isAccessible = true }
        val before = installed.get(CarLinkCore)
        installed.set(CarLinkCore, CarLinkConfig("Test", object : CarLinkHost {
            override fun openHome(context: android.content.Context, reason: CarLinkHost.OpenReason, address: String?,
                                  kind: com.carlink.core.core.PhoneKind?, name: String?) = Unit
            override fun onEngineHint(context: android.content.Context, hint: String) { hints += hint }
        }))
        try {
            started()
            events.clear()
            EngineHints.send(app, "HOTSPOT_UNREADABLE")
            idle()
            assertEquals(listOf("HOTSPOT_UNREADABLE"), hints)
            assertEquals(emptyList<AdapterEvent>(), events)
        } finally {
            installed.set(CarLinkCore, before)
        }
    }

    @Test fun startSendsTheWirelessCommandWithPhoneAndProfile() {
        val a = started(VehicleProfile.BYD_DILINK)
        val start = commands.single()
        assertEquals(P.COMMAND_START_WIRELESS, command(start))
        assertEquals("AA:BB:CC:DD:EE:FF", start.getStringExtra(P.EXTRA_ADDRESS))
        assertEquals("BYD_DILINK", start.getStringExtra(P.EXTRA_VEHICLE_PROFILE))
        assertEquals(listOf(AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE)), events)
        assertTrue(a.hasSession())
        assertEquals(Engine.ANDROID_AUTO, a.engine)
    }

    @Test fun usbStartCarriesTheAttachedDevice() {
        val a = adapter()
        a.start(SessionPlan(Engine.ANDROID_AUTO, Transport.USB, null, null, "Pixel", usbAttach = Intent())) {}
        assertEquals(P.COMMAND_START_USB, command(commands.single()))
    }

    @Test fun aPhoneWithoutAnAddressIsKnownByItsMakeAndModel() { // #97: the ZJ module never says the address
        val a = adapter()
        alive = true
        a.start(wirelessPlan().copy(phoneAddress = null)) {}
        idle()
        event(EngineEvent.PHONE_INFO.name, "name=Android;brand=Xiaomi+23078PND5G")
        assertEquals("MODULE:XIAOMI 23078PND5G" to "Xiaomi 23078PND5G", com.carlink.core.detect.ModulePhone.current)
    }

    /** The phone the engine reports for [plan], as ModulePhone keeps it. */
    private fun reported(plan: SessionPlan, detail: String = "name=Android;brand=Xiaomi+23078PND5G"): Pair<String, String>? {
        alive = false // no engine left over from the session before
        val a = adapter()
        alive = true
        a.start(plan) {}
        idle()
        event(EngineEvent.PHONE_INFO.name, detail)
        return com.carlink.core.detect.ModulePhone.current.also { a.release(); adapters -= a }
    }

    @Test fun aPhoneAskedForByItsAddressGetsNoSecondEntryOnAnyPath() { // the head unit server pokes no address
        assertEquals(null, reported(wirelessPlan()))
        assertEquals(null, reported(wirelessPlan().copy(path = WirelessPath.HEADUNIT_SERVER)))
        assertEquals(null, reported(wirelessPlan().copy(path = WirelessPath.HEADUNIT_SERVER, phoneAddress = null)))
    }

    @Test fun aPhonePairedWithThisScreenGetsNoSecondEntry() {
        val known = com.carlink.core.detect.KnownPhones(app)
        val paired = org.robolectric.shadows.ShadowBluetoothDevice.newInstance("AA:BB:CC:DD:EE:01")
        shadowOf(paired).setName("Sam's phone")
        val adapter = app.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter
        shadowOf(adapter).setBondedDevices(setOf(paired))
        val unnamed = wirelessPlan().copy(phoneAddress = null)
        assertEquals("another phone is saved", "MODULE:XIAOMI 23078PND5G", reported(unnamed)?.first)
        assertEquals(null, reported(unnamed, "name=Sam%27s+phone;brand=Xiaomi+23078PND5G"))
        // From then on its model is known, so a start that says only that finds it too.
        assertEquals("Xiaomi 23078PND5G", known.factsOf(paired.address).model?.value)
        assertEquals(null, reported(unnamed))
    }

    @Test fun aModulePhoneKeyIsNeverPokedAsABluetoothAddress() {
        val a = adapter()
        a.start(wirelessPlan().copy(phoneAddress = "MODULE:XIAOMI 23078PND5G")) {}
        assertEquals(null, commands.single().getStringExtra(P.EXTRA_ADDRESS))
    }

    @Test fun aModulePhoneKeyIsNotSentAsABluetoothAddressOverTheCable() {
        val a = adapter()
        a.start(SessionPlan(Engine.ANDROID_AUTO, Transport.USB, null, "MODULE:XIAOMI 23078PND5G", "Xiaomi 13T Pro", usbAttach = Intent())) {}
        assertEquals(P.COMMAND_START_USB, command(commands.single()))
        assertEquals(null, commands.single().getStringExtra(P.EXTRA_ADDRESS))
    }

    @Test fun engineReportsBecomeAdapterEvents() {
        started()
        event(EngineEvent.BT_CHANNEL_ACCEPTED.name, "address=AA:BB:CC:DD:EE:FF")
        state(P.CONNECTION_CONNECTING)
        state(P.CONNECTION_TRANSPORT_STARTED, firstFrame = true)
        assertEquals(listOf(
            AdapterEvent.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE),
            AdapterEvent.Progress(2, 4, ProgressStage.HANDSHAKE),
            AdapterEvent.Progress(4, 4, ProgressStage.STARTING_PROJECTION),
            AdapterEvent.Connected,
        ), events)
    }

    @Test fun stopCompletesOnlyOnTheMatchingAcknowledgement() {
        val a = started()
        var stoppedCalls = 0
        a.stop { stoppedCalls++ }
        a.stop { stoppedCalls++ } // a second caller joins the same stop
        val stop = commands.filter { command(it) == P.COMMAND_STOP }.single()
        val token = stop.getLongExtra(P.EXTRA_TOKEN, -1)
        assertTrue(a.hasSession())
        stopped(token + 1)
        assertEquals(0, stoppedCalls)
        assertTrue(a.hasSession())
        stopped(token)
        assertEquals(2, stoppedCalls)
        assertFalse(a.hasSession())
    }

    @Test fun aGroupKeptAfterDisconnectIsForgottenOnceTheEnginesGraceIsOver() {
        // ":aa" removes it by itself and tells no one: a later start must not run an Android Auto stop for it.
        val a = started()
        a.stopForDriver {}
        val token = commands.last { command(it) == P.COMMAND_STOP }.getLongExtra(P.EXTRA_TOKEN, -1)
        // ":aa" arms its grace only once AapService has stopped (up to 6 s), right before it acknowledges.
        advance(6_000)
        stopped(token, group = null) // a kept group is not reported as released
        assertTrue(a.hasKeptGroup("AA:BB:CC:DD:EE:FF"))
        advance(AndroidAutoAdapter.GROUP_GRACE_MILLIS - 1_000)
        assertTrue("a relaunch inside the grace still finds it", a.hasKeptGroup(null))
        advance(5_000)
        assertFalse(a.hasKeptGroup(null))
    }

    @Test fun nothingIsReportedOnceStopping() {
        val a = started()
        events.clear()
        a.stop {}
        event(EngineEvent.WIFI_OFF.name)
        state(P.CONNECTION_CONNECTING)
        assertEquals(emptyList<AdapterEvent>(), events)
    }

    @Test fun stopWithNothingRunningCompletesAtOnce() {
        val a = adapter()
        var done = false
        a.stop { done = true }
        idle()
        assertTrue(done)
        assertTrue(commands.isEmpty())
    }

    @Test fun anUnansweredStopCompletesAfterItsTimeout() {
        // It also removes the Wi-Fi Direct group the engine may still hold (connection audit #8); checked below.
        val a = started()
        var done = false
        a.stop { done = true }
        advance(19_000)
        assertFalse(done)
        advance(1_500)
        assertTrue(done)
        assertFalse(a.hasSession())
        assertEquals(1, groupRemovals)
    }

    @Test fun theEngineProcessDyingFailsTheSessionButKeepsItOpenUntilCleanedUp() {
        val a = started()
        advance(6_000)
        alive = false
        advance(4_000)
        assertEquals(FailureReason.ENGINE_STOPPED, (events.last() as AdapterEvent.Failed).reason)
        assertTrue("the group may outlive the process", a.hasSession())
        a.stop {}
        val token = commands.last { command(it) == P.COMMAND_STOP }.getLongExtra(P.EXTRA_TOKEN, -1)
        stopped(token)
        assertFalse(a.hasSession())
    }

    /** Android (or a settings read) brought ":aa" back between two checks: the new process knows nothing of the session. */
    @Test fun aReplacedEngineProcessIsADeadOneAtOnce() {
        val a = started()
        state(P.CONNECTION_TRANSPORT_STARTED, firstFrame = true)
        state(P.CONNECTION_DISCONNECTED, running = false, pid = 200)
        assertEquals(FailureReason.ENGINE_STOPPED, (events.last() as AdapterEvent.Failed).reason)
        assertTrue("open until the leftovers are cleaned up", a.hasSession())
    }

    /** The driver's Exit stops the service in the same process: not a crash, so nothing may start it again. */
    @Test fun aServiceThatStoppedInTheSameProcessIsNotADeadProcess() {
        started()
        state(P.CONNECTION_TRANSPORT_STARTED, firstFrame = true)
        event(EngineEvent.SESSION_ENDED.name, "userExit=false;clean=false")
        state(P.CONNECTION_DISCONNECTED, running = false)
        assertEquals(FailureReason.ENGINE, (events.last() as AdapterEvent.Failed).reason)
    }

    /** ":aa" died between sessions: the first report of a session says which process runs it. */
    @Test fun anotherProcessThanTheLastSessionsIsFine() {
        val a = started()
        state(P.CONNECTION_CONNECTING, pid = 100)
        a.stop {}
        stopped(commands.last { command(it) == P.COMMAND_STOP }.getLongExtra(P.EXTRA_TOKEN, -1))
        events.clear()
        a.start(wirelessPlan()) { e -> events += e }
        state(P.CONNECTION_CONNECTING, pid = 200)
        assertTrue("$events", events.none { it is AdapterEvent.Failed })
    }

    @Test fun anEngineFoundAtStartUpCountsAsASessionUntilItReportsIdle() {
        alive = true
        val a = adapter()
        assertTrue(a.hasSession())
        assertEquals(P.COMMAND_REPORT, command(commands.single()))
        state(P.CONNECTION_DISCONNECTED, running = false)
        assertFalse(a.hasSession())

        val running = adapter()
        state(P.CONNECTION_TRANSPORT_STARTED, running = true)
        assertTrue("an engine nobody started must be stopped first", running.hasSession())
    }

    @Test fun aSessionKeptAtStartUpIsFollowedUntilItEnds() {
        alive = true
        val a = adapter()
        var kept: Boolean? = null
        a.whenOrphanKnown { kept = it }
        state(P.CONNECTION_TRANSPORT_STARTED, running = true)
        assertEquals(true, kept)
        assertTrue(a.hasSession())
        assertTrue(a.keptSessionProjects())
        // The phone left: Android Auto disconnects, AapService still up a moment.
        state(P.CONNECTION_DISCONNECTED, running = true)
        assertFalse("no picture any more", a.keptSessionProjects())
        assertTrue("still something to stop", a.hasSession())
        state(P.CONNECTION_DISCONNECTED, running = false)
        assertFalse(a.hasSession())
    }

    @Test fun aKeptSessionWhoseProcessDiedNoLongerProjects() {
        alive = true
        val a = adapter()
        a.whenOrphanKnown {}
        state(P.CONNECTION_TRANSPORT_STARTED, running = true)
        assertTrue(a.keptSessionProjects())
        alive = false // ":aa" killed for memory: no report comes
        assertFalse(a.keptSessionProjects())
        assertTrue("a stop still cleans up after it", a.hasSession())
    }

    @Test fun aSilentEngineProcessAtStartUpIsTreatedAsIdle() {
        alive = true
        val a = adapter()
        advance(5_500)
        assertFalse(a.hasSession())
    }

    @Test fun thePhoneIsWokenAgainWhileItDoesNotAnswer() {
        started()
        advance(46_000)
        val poke = commands.last()
        assertEquals(P.COMMAND_POKE, command(poke))
        assertEquals("AA:BB:CC:DD:EE:FF", poke.getStringExtra(P.EXTRA_ADDRESS))
        assertTrue(events.contains(AdapterEvent.Retrying(1, FailureReason.PHONE_DID_NOT_ANSWER)))
    }

    @Test(expected = IllegalStateException::class)
    fun startWhileASessionIsOpenIsABug() {
        val a = started()
        a.start(wirelessPlan()) {}
    }

    // ---- RELIABILITY_AUDIT K2 and the stall watchdog's recoveries ----

    @Test fun aUsbSessionEndingBeforeAnyFrameSendsTheAccessorySwitchAgain() {
        val a = adapter()
        alive = true
        a.start(SessionPlan(Engine.ANDROID_AUTO, Transport.USB, null, null, "S25", usbAttach = Intent())) { e -> events += e }
        idle()
        state(P.CONNECTION_CONNECTING)
        state(P.CONNECTION_DISCONNECTED)
        advance(1_100)
        assertEquals(P.COMMAND_RESWITCH_USB, command(commands.last()))
        assertEquals(FailureReason.USB, (events.last() as AdapterEvent.Retrying).reason)
        // No new session within the re-plug window: say so in seconds, not after 60 s.
        advance(AaSessionTracker.Limits().staleReplugMillis + 1_000)
        val failed = events.last() as AdapterEvent.Failed
        assertTrue(failed.detail!!.startsWith("unplug the phone"))
    }

    @Test fun theWatchdogCanNudgeAWirelessPhoneAndReswitchAUsbOne() {
        val wireless = started()
        assertTrue(wireless.recover(RecoveryAction.NUDGE))
        assertEquals(P.COMMAND_POKE, command(commands.last()))
        assertFalse(wireless.recover(RecoveryAction.RESWITCH_USB))
        assertFalse(wireless.recover(RecoveryAction.RETRY_STEP))
        wireless.stop {}
        assertFalse("not while stopping", wireless.recover(RecoveryAction.NUDGE))

        alive = false // a fresh adapter that finds no engine left running
        val usb = adapter()
        usb.start(SessionPlan(Engine.ANDROID_AUTO, Transport.USB, null, null, "S25", usbAttach = Intent())) {}
        assertTrue(usb.recover(RecoveryAction.RESWITCH_USB))
        assertEquals(P.COMMAND_RESWITCH_USB, command(commands.last()))
        assertFalse(usb.recover(RecoveryAction.NUDGE))
    }
}
