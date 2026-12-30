package com.shilapi.xcertplay.network

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** CarLink: a car hotspot that is on but carried by nothing is restarted once, and never left off. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29])
class CarHotspotRestartTest {
    private val ipv4 = InetAddress.getByName("192.168.43.1")
    private fun iface(name: String, address: InetAddress? = null, up: Boolean = address != null) =
        HotspotInterfaceSnapshot(name, 7, up, listOfNotNull(address), wirelessInterfaceName(name))
    private fun snapshot(vararg interfaces: HotspotInterfaceSnapshot, on: Boolean? = true, consistent: Boolean = true,
        upstreams: Set<String>? = emptySet(), default: String? = null) =
        HotspotNetworkSnapshot(interfaces.toList(), emptySet(), upstreams, default, consistent, on, emptySet())

    // The readings of DiPlay issue #1500: wlan0 down without an address, no tethered interface.
    private val stuck = snapshot(iface("dummy0", InetAddress.getByName("fe80::1")), iface("wlan0"), iface("seth_lte0"))

    // When it counts as stuck.

    @Test fun aHotspotThatIsOnWithoutAnyAddressIsStuck() {
        assertTrue(hotspotStuck(stuck, null))
        assertTrue(hotspotStuck(snapshot(iface("wlan0"), iface("seth_lte1", InetAddress.getByName("10.1.2.3")), iface("eth0", ipv4), default = "eth0"), null))
        assertTrue(hotspotStuck(snapshot(iface("ap0"), iface("wlan0", ipv4), upstreams = setOf("wlan0"), default = "wlan0"), "ap0"))
    }

    @Test fun mobileDataAddressesAreNotTheHotspots() {
        val mobile = InetAddress.getByName("192.0.0.4")
        assertTrue(hotspotStuck(snapshot(iface("wlan0"), iface("v4-rmnet_data0", mobile), iface("sipa_eth1", InetAddress.getByName("10.1.2.3"))), null))
    }

    @Test fun offOrUnreadableIsNotStuck() {
        assertFalse(hotspotStuck(stuck.copy(apEnabled = false), null))
        assertFalse(hotspotStuck(stuck.copy(apEnabled = null), null))
        assertFalse(hotspotStuck(stuck.copy(consistent = false), null))
        assertFalse(hotspotStuck(stuck.copy(wifiUpstreams = null), null))
        assertFalse(hotspotStuck(stuck.copy(interfaces = emptyList()), null))
    }

    @Test fun anInterfaceThatMayServeDevicesIsLeftAlone() {
        val working = snapshot(iface("wlan0", ipv4), iface("eth0"))
        assertFalse(hotspotStuck(working, null))
        assertFalse("a mistyped name must not cut off a working hotspot", hotspotStuck(working, "wlan7"))
        assertFalse(hotspotStuck(snapshot(iface("wlan0", ipv4), default = "wlan0"), null))
        assertFalse("wired: not Android's hotspot", hotspotStuck(stuck, "eth0.3"))
    }

    // When the wait asks for it.

    private var now = 0L
    private fun await(restart: (() -> Boolean)?, cancelled: () -> Boolean = { false }, sample: () -> HotspotNetworkSnapshot) =
        ManualHotspotReadiness(sample, cancelled, { now += it }, { now }, restartStuck = restart).await(15_000)

    @Test fun aStuckHotspotIsRestartedOnceAndGetsTimeToComeUp() {
        val asked = mutableListOf<Long>()
        val selected = await({ asked += now; now += 9_000; true }) {
            if (now < 16_000) stuck else HotspotNetworkSnapshot(listOf(iface("wlan0", ipv4)), setOf("wlan0"), emptySet(), null)
        }
        assertEquals("wlan0", selected.name)
        assertEquals(listOf(5_000L), asked)
        assertEquals(16_500L, now)
    }

    @Test fun aRestartThatFailedIsNotRepeatedAndAddsNoTime() {
        var asked = 0
        assertThrows(WirelessStartupException::class.java) { await({ asked++; false }) { stuck } }
        assertEquals(1, asked)
        assertEquals(15_000L, now)
    }

    @Test fun aHotspotThatComesUpInTimeIsNotRestarted() {
        var asked = 0
        await({ asked++; true }) { if (now < 4_750) stuck else snapshot(iface("wlan0", ipv4)).copy(apInterfaces = setOf("wlan0")) }
        assertEquals(0, asked)
    }

    @Test fun theWaitStartsAgainWhenTheHotspotWasOffOrServingInBetween() {
        val asked = mutableListOf<Long>()
        assertThrows(WirelessStartupException::class.java) {
            await({ asked += now; false }) { if (now == 4_000L) stuck.copy(apEnabled = false) else stuck }
        }
        assertEquals(listOf(9_250L), asked)
    }

    @Test fun withoutTheHookNothingChanges() {
        assertThrows(WirelessStartupException::class.java) { await(null) { stuck } }
        assertEquals(15_000L, now)
    }

    // The restart itself.

    private val steps = mutableListOf<String>()
    private val answers = mutableListOf<Boolean>()
    private var off = false
    private fun run(lock: Boolean = true, stop: () -> Unit = { off = true }, stopped: () -> Boolean = { off }, start: () -> Boolean = { off = false; true }) =
        CarHotspotRestart.run({ lock }, { steps += "unlock" }, { steps += "stop"; stop() }, stopped, { steps += "start"; start() }, {}, answers::add, {})

    @Test fun itStopsThenStarts() {
        run()
        assertEquals(listOf("stop", "start", "unlock"), steps)
        assertEquals(listOf(true), answers)
    }

    @Test fun aFailedStartIsTriedAgain() {
        var tries = 0
        run(start = { if (++tries < 3) error("no") else true })
        assertEquals(3, tries)
        assertEquals(listOf(true), answers)
    }

    @Test fun aRefusedStopStartsNothing() {
        run(stop = { throw SecurityException("no") })
        assertEquals(listOf("stop", "unlock"), steps)
        assertEquals(listOf(false), answers)
    }

    @Test fun aStopThatTakesEffectLateIsStillUndone() {
        var polls = 0
        run(stop = {}, stopped = { ++polls > 30 })
        assertEquals(listOf("stop", "unlock", "start"), steps)
        assertEquals(listOf(false), answers)
    }

    @Test fun aHotspotTheDriverSwitchesOffAfterARefusedStopStaysOff() {
        var polls = 0
        var starts = 0
        run(stop = { throw SecurityException("no") }, stopped = { ++polls > 3 }, start = { starts++; true })
        assertEquals(0, starts)
    }

    @Test fun itCountsAsRunningUntilTheWorkEnds() {
        val go = CountDownLatch(1)
        assertFalse(CarHotspotRestart.running)
        assertFalse("the caller gave up", CarHotspotRestart.runDetached({ false }, waitMillis = 50) { go.await(5, TimeUnit.SECONDS) })
        assertTrue(CarHotspotRestart.running)
        go.countDown()
        repeat(100) { if (CarHotspotRestart.running) Thread.sleep(20) }
        assertFalse(CarHotspotRestart.running)
    }

    @Test fun aHotspotBeingSwitchedAlreadyIsLeftAlone() {
        run(lock = false)
        assertTrue(steps.isEmpty())
    }

    @Test fun aCancelledConnectionDoesNotStopTheStartThatFollows() {
        val stopped = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val started = CountDownLatch(1)
        val result = CarHotspotRestart.runDetached(cancelled = { stopped.count == 0L }) { answer ->
            stopped.countDown()
            goOn.await()
            started.countDown()
            answer(true)
        }
        assertFalse(result)
        goOn.countDown()
        assertTrue(started.await(5, TimeUnit.SECONDS))
    }

    @Test fun anInterruptedCallerDoesNotStopItEither() {
        val started = CountDownLatch(1)
        Thread.currentThread().interrupt()
        assertFalse(CarHotspotRestart.runDetached({ false }) { started.countDown() })
        assertTrue(Thread.interrupted())
        assertTrue(started.await(5, TimeUnit.SECONDS))
    }

    @Test fun onlyAStartThatWorkedOnThisFirmwareCounts() {
        val app = RuntimeEnvironment.getApplication()
        assertFalse(CarHotspotRestart.canStartAgain(app))
        CarHotspotRestart.rememberStart(app)
        assertTrue(CarHotspotRestart.canStartAgain(app))
        app.getSharedPreferences("diplay_car_hotspot", 0).edit().putString("app_start_worked_on", "older firmware").commit()
        assertFalse(CarHotspotRestart.canStartAgain(app))
    }

    @Test fun stoppedMeansFullyOff() {
        assertEquals(listOf(false, true, false, false, true), (10..14).map(CarHotspotStatus::stateStopped))
        assertEquals(null, CarHotspotStatus.stateStopped(null))
    }

    @Test @Config(sdk = [33]) fun theStopCallExistsOnAndroid13() {
        assertEquals("stopTethering", Class.forName("android.net.TetheringManager").getMethod("stopTethering", Int::class.javaPrimitiveType).name)
    }
}
