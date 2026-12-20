package com.carlink.core.connection.aa

import android.app.Application
import android.hardware.usb.UsbDevice
import com.andrerinas.openheadunit.aap.AapService
import com.carlink.core.settings.VehicleProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

/** The ":aa" command logic against a fake DiAuto. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AaCommandHandlerTest {
    private class FakeEngine : AaEngineAccess {
        var running = false
        var busy = false
        var stopsWork = true
        var config = WirelessConfig(3, 0, "", "", "", "0")
        var group: P2pGroupReading = P2pGroupReading.NONE
        /** What the group becomes once the service stops (the engine's own teardown). */
        var groupAfterServiceStop: P2pGroupReading? = null
        var kept: String? = "DIRECT-K7-CarLink"
        var recorded: String? = "DIRECT-K7-CarLink"
        val started = mutableListOf<Pair<String?, String?>>()
        var targets: String? = null
        var removals = 0
        var staticBssidReset = false
        var claim: Boolean? = null
        var permission = true
        /** Permission the system grants by itself after the first check (the re-attach matched "Always"). */
        var grantedAfterFirstCheck = false
        var permissionRequested = false
        var switchWorks = true
        var switched = 0
        var resets = 0
        var accessory = false
        var refuseStarts = false
        /** For each fresh AapService start: whether CarLink was in front (while-in-use). */
        val startedInFront = mutableListOf<Boolean>()
        private var clock = 0L

        var front = true
        /** What Home opening does to [front]; null: it never comes to the front. */
        var frontAfterOpen: Boolean? = true
        var broughtToFront = 0
        override fun inFront() = front
        override fun bringToFront() { broughtToFront++; frontAfterOpen?.let { front = it } }
        override fun isServiceRunning() = running
        override fun isBusy() = busy
        override fun startService(action: String?, mac: String?): Boolean {
            if (refuseStarts) return false
            started += action to mac
            if (action != AapService.ACTION_STOP_SERVICE && !running) startedInFront += front
            if (action == AapService.ACTION_STOP_SERVICE) {
                if (stopsWork) {
                    running = false
                    groupAfterServiceStop?.let { group = it }
                }
            } else running = true
            return true
        }
        override fun wirelessConfig() = config
        override fun setPokeTargets(mac: String) { targets = mac }
        override fun keptGroupName() = kept
        override fun recordedGroupName() = recorded
        override fun currentGroup() = group
        override fun removeGroup() { removals++; group = P2pGroupReading.NONE }
        override fun resetStaticBssid() { staticBssidReset = true }
        override fun setClaimHiddenBottomStrip(claim: Boolean) { this.claim = claim }
        override fun isAccessory(device: UsbDevice) = accessory
        override fun hasUsbPermission(device: UsbDevice) = permission.also { if (grantedAfterFirstCheck) permission = true }
        override fun requestUsbPermission(device: UsbDevice) { permissionRequested = true }
        override fun switchToAccessory(device: UsbDevice): Boolean { switched++; return switchWorks }
        override fun resetUsb(device: UsbDevice): Boolean {
            resets++
            plainPhone = phoneAfterReset
            if (phoneAfterReset != null) accessory = false // back in its normal USB mode
            offBusUntil = clock + offBusAfterReset
            if (resetFailures > 0) { resetFailures--; return false }
            return resetWorks
        }
        var resetFailures = 0
        var resetWorks = true
        var offBusAfterReset = 0L
        private var offBusUntil = 0L
        var plainPhone: UsbDevice? = null
        var phoneAfterReset: UsbDevice? = null
        override fun plainAndroidPhone() = plainPhone?.takeIf { clock >= offBusUntil }
        override fun deviceName(device: UsbDevice) = "Pixel"
        override fun currentDevice(previous: UsbDevice): UsbDevice? = previous
        var accessoryOnBus: UsbDevice? = null
        override fun accessoryDevice(): UsbDevice? = accessoryOnBus?.takeIf { clock >= offBusUntil }
        var usbOnly: Boolean? = null
        override fun setUsbOnlySession(usbOnly: Boolean) { this.usbOnly = usbOnly }
        var keepGroup = false
        override fun setKeepGroupOnStop(keep: Boolean) { keepGroup = keep }
        override fun sleep(millis: Long) { clock += millis }
        override fun now() = clock
    }

    private val engine = FakeEngine()
    private val monitor = AaEngineMonitor()
    private val events = mutableListOf<Pair<String, String?>>()
    private val acks = mutableListOf<Triple<Long, Boolean, Boolean?>>()
    private var reports = 0
    private val scheduled = mutableListOf<Pair<Long, Long>>()
    private val handler = AaCommandHandler(engine, monitor, { k, d -> events += k to d },
        { t, s, g -> acks += Triple(t, s, g) }, { reports++ }, { g, d -> scheduled += g to d })

    private val phone = "aa:bb:cc:dd:ee:ff"
    private fun actions() = engine.started.map { it.first }
    private fun device(): UsbDevice = Shadow.newInstanceOf(UsbDevice::class.java)

    @Test fun aFreshWirelessStartArmsThenPokesExactlyTheChosenPhone() {
        handler.startWireless(phone, VehicleProfile.GENERIC)
        assertEquals(listOf(AapService.ACTION_START_WIRELESS, AapService.ACTION_NATIVE_AA_POKE), actions())
        assertEquals(phone, engine.started.last().second)
        assertEquals(phone, engine.targets)
        assertEquals(false, engine.claim)
        assertEquals(engine.config, monitor.armedWith)
        assertTrue(reports > 0)
    }

    @Test fun aStartInTheBackgroundBringsCarLinkToTheFrontFirst() {
        engine.front = false
        handler.startWireless(phone, VehicleProfile.GENERIC)
        assertEquals(1, engine.broughtToFront)
        assertEquals(listOf(true), engine.startedInFront)
        assertEquals("inFront=true", events.single { it.first == AaProtocol.KIND_BROUGHT_TO_FRONT }.second)
    }

    @Test fun aUsbStartInTheBackgroundStillStartsWhenHomeNeverComesUp() {
        engine.front = false
        engine.frontAfterOpen = null
        engine.accessory = true
        handler.startUsb(null, null, VehicleProfile.GENERIC)
        assertEquals(listOf(AapService.ACTION_CHECK_USB), actions())
        assertEquals(listOf(false), engine.startedInFront)
        assertEquals("inFront=false", events.single { it.first == AaProtocol.KIND_BROUGHT_TO_FRONT }.second)
    }

    @Test fun aRunningServiceOrAVisibleCarLinkOpensNothing() {
        handler.startWireless(phone, VehicleProfile.GENERIC)
        engine.front = false
        handler.poke(phone)
        assertEquals(0, engine.broughtToFront)
    }

    @Test fun aBydProfileLetsTheProjectionClaimTheHiddenStrip() {
        handler.startWireless(phone, VehicleProfile.BYD_DILINK)
        assertEquals(true, engine.claim)
    }

    @Test fun anIdleArmedServiceIsNotRestarted() {
        engine.running = true
        monitor.armed(engine.config)
        handler.startWireless(phone, VehicleProfile.GENERIC)
        assertEquals(listOf(AapService.ACTION_START_WIRELESS, AapService.ACTION_NATIVE_AA_POKE), actions())
    }

    @Test fun aBusyServiceIsLeftAlone() {
        engine.running = true
        engine.busy = true
        handler.startWireless(phone, VehicleProfile.GENERIC)
        assertEquals(emptyList<String?>(), actions())
        assertEquals("decision=ALREADY_ACTIVE", events.single { it.first == AaProtocol.KIND_START_DECISION }.second)
    }

    @Test fun changedWirelessSettingsForceARearmWithoutARestart() {
        engine.running = true
        monitor.armed(engine.config)
        engine.config = engine.config.copy(transport = 1, hotspotInterface = "wlan0")
        handler.startWireless(phone, VehicleProfile.GENERIC)
        assertEquals(listOf(AapService.ACTION_START_WIRELESS_SCAN, AapService.ACTION_NATIVE_AA_POKE), actions())
    }

    @Test fun aServiceThatStoodDownForAnotherP2pOwnerIsRestarted() {
        engine.running = true
        monitor.armed(engine.config)
        monitor.onEngineEvent("P2P_OWNED_BY_OTHER")
        handler.startWireless(phone, VehicleProfile.GENERIC)
        assertEquals(listOf(AapService.ACTION_STOP_SERVICE, AapService.ACTION_START_WIRELESS, AapService.ACTION_NATIVE_AA_POKE), actions())
        assertFalse(monitor.p2pOwnedByOther)
    }

    @Test fun carPlaysLeftoverGroupIsRemovedButAndroidAutosIsKept() {
        engine.group = P2pGroupReading(true, "DIRECT-dp0123456789ab-Ab12", true)
        handler.startWireless(phone, VehicleProfile.GENERIC)
        assertEquals(1, engine.removals)

        val kept = FakeEngine().apply { group = P2pGroupReading(true, "DIRECT-K7-CarLink", true) }
        AaCommandHandler(kept, AaEngineMonitor(), { _, _ -> }, { _, _, _ -> }, {}).startWireless(phone, VehicleProfile.GENERIC)
        assertEquals("PR #1006: no removal on start", 0, kept.removals)

        val foreign = FakeEngine().apply { group = P2pGroupReading(true, "DIRECT-zz-Mirror", true) }
        AaCommandHandler(foreign, AaEngineMonitor(), { _, _ -> }, { _, _, _ -> }, {}).startWireless(phone, VehicleProfile.GENERIC)
        assertEquals(0, foreign.removals)
    }

    @Test fun selfModeStartsSelfModeWithNoWirelessRoute() {
        handler.startSelf(VehicleProfile.GENERIC)
        assertEquals(listOf(AapService.ACTION_START_SELF_MODE), actions())
        assertEquals("no Wi-Fi Direct group or pokes", true, engine.usbOnly)
        assertNull(engine.targets)
        assertTrue(reports > 0)
    }

    @Test fun aRefusedServiceStartIsReported() {
        engine.refuseStarts = true
        handler.startWireless(phone, VehicleProfile.GENERIC)
        assertTrue(events.any { it.first == AaProtocol.KIND_START_REFUSED })
        assertNull(monitor.armedWith)
    }

    @Test fun stopWaitsForTheServiceAndTheEnginesGroupRelease() {
        engine.running = true
        engine.group = P2pGroupReading(true, "DIRECT-K7-CarLink", true)
        engine.groupAfterServiceStop = P2pGroupReading.NONE
        handler.stop(42L)
        assertEquals(listOf(AapService.ACTION_STOP_SERVICE), actions())
        assertEquals(listOf(Triple(42L, true, true as Boolean?)), acks)
        assertEquals(0, engine.removals)
        assertTrue(engine.staticBssidReset)
        assertEquals(false, engine.claim)
    }

    @Test fun stopRemovesAnAndroidAutoGroupTheEngineLeftBehind() {
        engine.group = P2pGroupReading(true, "DIRECT-K7-CarLink", true) // a process that died without its teardown
        handler.stop(7L)
        assertEquals("nothing to stop", emptyList<String?>(), actions())
        assertEquals(1, engine.removals)
        assertEquals(Triple(7L, true, true as Boolean?), acks.single())
    }

    @Test fun stopNeverTouchesAnotherAppsGroupAndSaysWhenItCannotTell() {
        engine.group = P2pGroupReading(true, "DIRECT-zz-Mirror", true)
        handler.stop(1L)
        assertEquals(0, engine.removals)
        assertEquals(true, acks.single().third)

        val blind = FakeEngine().apply { group = P2pGroupReading.UNKNOWN }
        val blindAcks = mutableListOf<Boolean?>()
        AaCommandHandler(blind, AaEngineMonitor(), { _, _ -> }, { _, _, g -> blindAcks += g }, {}).stop(2L)
        assertEquals(listOf<Boolean?>(null), blindAcks)
    }

    @Test fun aStopForARestartLeavesTheEnginesGroupUpUntilTheNextStart() {
        engine.running = true
        engine.group = P2pGroupReading(true, "DIRECT-K7-CarLink", true)
        handler.stop(5L, keepGroup = true)
        assertTrue("the engine is told to keep its group", engine.keepGroup)
        assertEquals(0, engine.removals)
        assertEquals(Triple(5L, true, null as Boolean?), acks.single())
        handler.startWireless(phone, VehicleProfile.GENERIC)
        assertFalse("the next start clears it, so a later exit removes the group", engine.keepGroup)
    }

    @Test fun aDriverDisconnectKeepsTheGroupForTheGraceAndTheTimerRemovesIt() {
        engine.running = true
        engine.group = P2pGroupReading(true, "DIRECT-K7-CarLink", true)
        handler.stop(5L, keepGroup = true, graceMillis = 30_000L)
        assertEquals(listOf(30_000L), scheduled.map { it.second })
        assertEquals(0, engine.removals)
        handler.releaseKeptGroup("grace expired", scheduled.single().first)
        assertEquals(1, engine.removals)
        handler.releaseKeptGroup("grace expired", scheduled.single().first)
        assertEquals("a second firing does nothing", 1, engine.removals)
    }

    @Test fun theNextWirelessStartWithinTheGraceReusesTheGroupAndCancelsTheTimer() {
        engine.running = true
        engine.group = P2pGroupReading(true, "DIRECT-K7-CarLink", true)
        handler.stop(5L, keepGroup = true, graceMillis = 30_000L)
        handler.startWireless(phone, VehicleProfile.GENERIC)
        handler.releaseKeptGroup("grace expired", scheduled.single().first)
        assertEquals(0, engine.removals)
    }

    @Test fun aPlainStopDuringTheGraceReleasesTheGroupAtOnce() {
        engine.running = true
        engine.group = P2pGroupReading(true, "DIRECT-K7-CarLink", true)
        handler.stop(5L, keepGroup = true, graceMillis = 30_000L)
        engine.running = false
        handler.stop(6L)
        assertEquals(1, engine.removals)
        handler.releaseKeptGroup("grace expired", scheduled.single().first)
        assertEquals("the stale timer is a no-op", 1, engine.removals)
    }

    @Test fun noGraceIsArmedWhenThereIsNoGroupOfOursToKeep() {
        engine.running = true
        engine.group = P2pGroupReading.NONE.copy(name = "DIRECT-zz-Mirror", isOwner = true)
        handler.stop(5L, keepGroup = true, graceMillis = 30_000L)
        assertTrue(scheduled.isEmpty())
    }

    @Test fun aServiceThatWillNotStopIsReported() {
        engine.running = true
        engine.stopsWork = false
        handler.stop(3L)
        assertFalse(acks.single().second)
    }

    @Test fun usbPerformsTheAccessorySwitchItself() {
        handler.startUsb(device(), phone, VehicleProfile.GENERIC)
        assertEquals("service up first, with no action", listOf<String?>(null), actions())
        assertEquals(1, engine.switched)
        assertEquals(phone, engine.targets)
    }

    @Test fun aStaleAccessoryAtStartIsResetBeforeAnyHandshake() {
        engine.accessory = true
        engine.phoneAfterReset = device()
        handler.startUsb(device(), null, VehicleProfile.GENERIC)
        assertEquals(1, engine.resets)
        assertFalse(AapService.ACTION_CHECK_USB in actions()) // no doomed handshake on the old stream
        assertEquals(1, engine.switched)
    }

    @Test fun aRestartWithoutTheAttachStillResetsAStaleAccessory() {
        engine.accessory = true
        engine.accessoryOnBus = device()
        engine.phoneAfterReset = device()
        handler.startUsb(null, null, VehicleProfile.GENERIC)
        assertEquals(1, engine.resets)
        assertFalse(AapService.ACTION_CHECK_USB in actions())
        assertEquals(1, engine.switched)
    }

    @Test fun aResetRefusedRightAfterAStopIsTriedAgain() { // size change, tablet 2026-11-11
        engine.accessory = true
        engine.phoneAfterReset = device()
        engine.resetFailures = 1
        handler.startUsb(device(), null, VehicleProfile.GENERIC)
        assertEquals(2, engine.resets)
        assertTrue(events.any { it.second == "result=reset=true;device=Pixel" })
        assertEquals(1, engine.switched)
    }

    @Test fun aPhoneBackFromTheResetIsSwitchedToAccessory() {
        engine.accessoryOnBus = device()
        engine.phoneAfterReset = device()
        handler.reswitchStaleAccessory()
        assertEquals(1, engine.resets)
        assertEquals(1, engine.switched)
    }

    @Test fun aPhoneSlowToReturnOrAFailedResetIsStillSwitched() { // open-headunit 1acf3792
        engine.accessoryOnBus = device()
        engine.phoneAfterReset = device()
        engine.offBusAfterReset = 6_000L // longer than the first 2 s look
        handler.reswitchStaleAccessory()
        assertEquals(1, engine.switched)
        engine.resetWorks = false
        engine.offBusAfterReset = 0L
        handler.reswitchStaleAccessory()
        assertTrue(events.any { it.second == "result=reset=false;device=Pixel" })
        assertEquals(2, engine.switched)
    }

    @Test fun aPermissionTheSystemGrantedWhileSettlingIsNotAskedAgain() {
        engine.permission = false
        engine.grantedAfterFirstCheck = true
        handler.startUsb(device(), null, VehicleProfile.GENERIC)
        assertFalse(engine.permissionRequested)
        assertEquals(1, engine.switched)
    }

    @Test fun usbAsksForPermissionAndSwitchesOnlyWhenGranted() {
        engine.permission = false
        val d = device()
        handler.startUsb(d, null, VehicleProfile.GENERIC)
        assertTrue(engine.permissionRequested)
        assertEquals(0, engine.switched)
        handler.onUsbPermission(d, granted = false)
        assertEquals("USB_PERMISSION_DENIED", events.last().first)
        handler.onUsbPermission(d, granted = true)
        assertEquals(1, engine.switched)
    }

    @Test fun aFailedSwitchIsReported() {
        engine.switchWorks = false
        handler.startUsb(device(), null, VehicleProfile.GENERIC)
        assertEquals(AaProtocol.KIND_AOA_SWITCH_FAILED, events.last().first)
    }

    @Test fun anUnknownDeviceIsLeftToTheEnginesCheck() {
        handler.startUsb(null, null, VehicleProfile.GENERIC)
        assertEquals(listOf(AapService.ACTION_CHECK_USB), actions())
        assertEquals(0, engine.switched)
        assertEquals(0, engine.resets)
    }

    /**
     * The receiver builds a new handler for every command, so nothing tells "this process switched
     * it" apart: a phone found in accessory mode is reset even right after this same handler
     * switched it (a restart for the interface size, tablet 2026-11-11).
     */
    @Test fun anAccessoryFoundAtStartIsResetEvenAfterThisHandlerSwitchedIt() {
        handler.startUsb(device(), null, VehicleProfile.GENERIC)
        assertEquals(1, engine.switched)
        engine.accessory = true
        engine.phoneAfterReset = device()
        engine.started.clear()
        handler.startUsb(device(), null, VehicleProfile.GENERIC)
        assertEquals(1, engine.resets)
        assertFalse(AapService.ACTION_CHECK_USB in actions()) // no doomed handshake on the old stream
        assertEquals(2, engine.switched)
    }

    @Test fun pokeOnlyAnIdleRunningEngine() {
        handler.poke(phone)
        engine.running = true
        engine.busy = true
        handler.poke(phone)
        engine.busy = false
        handler.poke(phone)
        assertEquals(listOf(AapService.ACTION_NATIVE_AA_POKE), actions())
    }

    // ---- RELIABILITY_AUDIT K2 / K10 ----

    @Test fun aStaleAccessoryIsResetUnlessASessionIsAlreadyUnderWay() {
        handler.reswitchStaleAccessory()
        assertEquals("result=no-accessory", events.last().second)
        engine.accessoryOnBus = device()
        handler.reswitchStaleAccessory()
        assertEquals(AaProtocol.KIND_AOA_RESWITCH, events.last().first)
        assertTrue(events.last().second!!.startsWith("result=reset=true"))
        assertEquals(1, engine.resets)
        assertEquals(1, engine.switched) // still an accessory after the reset: a fresh handshake
        engine.busy = true
        handler.reswitchStaleAccessory()
        assertTrue(events.last().second!!.startsWith("result=busy"))
        assertEquals(1, engine.resets)
    }

    @Test fun usbSessionsArmNoWirelessAndTheFlagIsClearedAfterwards() {
        handler.startUsb(device(), phone, VehicleProfile.GENERIC)
        assertEquals(true, engine.usbOnly)
        handler.stop(1L)
        assertEquals(false, engine.usbOnly)
        handler.startUsb(device(), phone, VehicleProfile.GENERIC)
        handler.startWireless(phone, VehicleProfile.GENERIC)
        assertEquals("a wireless start arms wireless again", false, engine.usbOnly)
    }

    private var stopAsked = false
    private val stoppable = AaCommandHandler(engine, monitor, { k, d -> events += k to d },
        { t, s, g -> acks += Triple(t, s, g) }, { reports++ }, { g, d -> scheduled += g to d }, cancelled = { stopAsked })

    @Test fun aStartIssuedBeforeAStopStartsNothingAndRefusesNothing() {
        stopAsked = true
        stoppable.startWireless(phone, VehicleProfile.GENERIC)
        stoppable.startUsb(device(), phone, VehicleProfile.GENERIC)
        assertEquals(emptyList<String>(), actions())
        assertEquals(0, engine.switched)
        assertTrue("the stopping main process is not told the start was refused", events.none { it.first == AaProtocol.KIND_START_REFUSED })
    }

    @Test fun aPermissionAnsweredAfterAStopSwitchesNothing() {
        stopAsked = true
        stoppable.onUsbPermission(device(), granted = true)
        stoppable.onUsbPermission(device(), granted = false)
        assertEquals(0, engine.switched)
        assertTrue(events.isEmpty())
    }

    @Test fun aStopTheStartWasWaitingOnEndsItsWaits() {
        engine.accessory = true
        engine.permission = false
        stopAsked = false
        val before = engine.now()
        // The stale-accessory wait would run 3 s twice with nobody answering; a stop ends it at once.
        stopAsked = true
        stoppable.startUsb(device(), null, VehicleProfile.GENERIC)
        assertTrue("no waiting once a stop was asked for", engine.now() - before < 1_000)
    }

    @Test fun theStopEpochCountsEveryStopAsked() {
        val epoch = monitor.stopEpoch
        assertEquals(epoch + 1, monitor.noteStopRequested())
        assertEquals(epoch + 1, monitor.stopEpoch)
    }
}
