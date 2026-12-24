package com.carlink.app.ui.home

import com.carlink.core.core.Engine
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.Transport
import com.carlink.core.detect.BluetoothAvailability
import com.carlink.core.settings.WirelessPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home's Concept E zones, derived from existing state (HomeFlow.kt). */
class HomeFlowTest {
    private fun line(mode: HomeMode, link: LinkState = LinkState.Idle, bt: BluetoothAvailability = BluetoothAvailability.READY,
                     module: Boolean = false, idle: WirelessPath? = WirelessPath.WIFI_DIRECT, hasPhone: Boolean = true) =
        connectionLine(mode, link, bt, module, idle, hasPhone)

    private fun states(line: ConnectionLine) = line.stops.map { it.state }

    @Test fun readyShowsEachPartAndThePhoneReady() {
        val l = line(HomeMode.READY_PHONE)
        assertEquals(listOf(NodeState.DONE, NodeState.DONE, NodeState.READY, NodeState.WAIT), states(l))
        assertEquals(WirelessPath.WIFI_DIRECT, l.network.path)
        assertEquals(LineValue.NOT_STARTED, l.picture.value)
        assertEquals(listOf(Segment.ON, Segment.ON, Segment.OFF), l.segments())
        assertEquals(LineValue.NO_PHONE, line(HomeMode.READY_EMPTY, hasPhone = false).phone.value)
    }

    @Test fun connectingShowsThePhonesStepAndTheSessionsOwnPath() {
        val link = LinkState(LinkStage.CONNECTING, Engine.CARPLAY, Transport.WIRELESS, "iPhone", 3, 4, path = WirelessPath.CAR_HOTSPOT)
        val l = line(HomeMode.CONNECTING, link)
        assertEquals(listOf(NodeState.DONE, NodeState.DONE, NodeState.ACTIVE, NodeState.WAIT), states(l))
        assertEquals("the running session's path, not the next start's", WirelessPath.CAR_HOTSPOT, l.network.path)
        assertEquals(3, l.phone.step)
        assertEquals(listOf(Segment.ON, Segment.HALF, Segment.OFF), l.segments())
        val picture = line(HomeMode.CONNECTING, link.copy(step = 4))
        assertEquals(NodeState.DONE, picture.phone.state)
        assertEquals(NodeState.ACTIVE, picture.picture.state)
    }

    @Test fun aUsbSessionShowsTheCableNotBluetoothOrWifi() {
        val link = LinkState(LinkStage.CONNECTED, Engine.ANDROID_AUTO, Transport.USB, "Pixel", 4, 4)
        val l = line(HomeMode.CONNECTED, link, bt = BluetoothAvailability.OFF)
        assertEquals(LineValue.CABLE, l.bluetooth.value)
        assertEquals(LineValue.USB_CABLE, l.network.value)
        assertEquals(LineValue.ENGINE, l.picture.value)
        assertEquals(Engine.ANDROID_AUTO, l.picture.engine)
        assertEquals(List(4) { NodeState.DONE }, states(l))
    }

    @Test fun aFailureBreaksTheLineWhereItsPartIs() {
        fun failed(problem: LinkProblem, step: Int = 0) =
            LinkState(LinkStage.FAILED, Engine.CARPLAY, Transport.WIRELESS, "iPhone", step, 4, problem = problem)
        val hotspot = line(HomeMode.FAILED, failed(LinkProblem.CAR_HOTSPOT_OFF))
        assertEquals(listOf(NodeState.DONE, NodeState.FAIL, NodeState.WAIT, NodeState.WAIT), states(hotspot))
        assertEquals(LineValue.HOTSPOT_OFF, hotspot.network.value)
        assertEquals(listOf(Segment.ON, Segment.OFF, Segment.OFF), hotspot.segments())
        assertEquals(NodeState.FAIL, line(HomeMode.FAILED, failed(LinkProblem.PHONE_DID_NOT_ANSWER)).phone.state)
        assertEquals(NodeState.FAIL, line(HomeMode.FAILED, failed(LinkProblem.LINK_TOO_WEAK)).picture.state)
        assertEquals(NodeState.FAIL, line(HomeMode.FAILED, failed(LinkProblem.BLUETOOTH)).bluetooth.state)
        assertEquals(LineValue.PHONE_HOTSPOT, line(HomeMode.FAILED, failed(LinkProblem.SAME_WIFI_PHONE_HOTSPOT)).network.value)
        assertEquals(LineValue.WIFI_OFF, line(HomeMode.FAILED, failed(LinkProblem.WIFI_OFF)).network.value)
        assertEquals(LineStop(NodeState.FAIL, LineValue.MODULE), line(HomeMode.FAILED, failed(LinkProblem.EXTERNAL_BLUETOOTH)).bluetooth)
        // Never a red "On", "Same Wi-Fi" or "Plugged in": what failed has its own words.
        assertEquals(LineValue.NO_LINK, line(HomeMode.FAILED, failed(LinkProblem.BLUETOOTH)).bluetooth.value)
        assertEquals(LineValue.NO_LINK, line(HomeMode.FAILED, failed(LinkProblem.BLUETOOTH), module = true).bluetooth.value)
        assertEquals(LineValue.UNUSABLE, line(HomeMode.FAILED, failed(LinkProblem.BLUETOOTH_UNUSABLE)).bluetooth.value)
        assertEquals(LineValue.NO_LINK, line(HomeMode.FAILED, failed(LinkProblem.USB).copy(transport = Transport.USB)).bluetooth.value)
        LinkProblem.entries.forEach { problem ->
            val l = line(HomeMode.FAILED, failed(problem))
            assertFalse(problem.name, l.bluetooth == LineStop(NodeState.FAIL, LineValue.ON))
            assertFalse(problem.name, l.network.state == NodeState.FAIL && l.network.value == LineValue.PATH)
        }
        // The dock repeats a setting's own fault, not the attempt's.
        assertTrue(LineValue.NO_LINK.aboutTheAttempt && LineValue.PHONE_NOT_JOINED.aboutTheAttempt)
        assertFalse(LineValue.OFF.aboutTheAttempt || LineValue.PASSWORD_NEEDED.aboutTheAttempt)
        // No step of its own: the step the attempt was on.
        assertEquals(LineNode.PHONE, failedNode(failed(LinkProblem.ENGINE, step = 2)))
        assertEquals(LineNode.PICTURE, failedNode(failed(LinkProblem.ENGINE, step = 4)))
        // Every problem lands on some stop, so a failure always shows red somewhere.
        LinkProblem.entries.forEach { problem ->
            assertTrue(problem.name, line(HomeMode.FAILED, failed(problem)).stops.any { it.state == NodeState.FAIL })
        }
    }

    @Test fun bluetoothOffIsRedUnlessTheStereosModuleCarriesIt() {
        assertEquals(NodeState.FAIL, line(HomeMode.BLUETOOTH_OFF, bt = BluetoothAvailability.OFF).bluetooth.state)
        val module = line(HomeMode.READY_PHONE, bt = BluetoothAvailability.OFF, module = true).bluetooth
        assertEquals(LineStop(NodeState.DONE, LineValue.MODULE), module)
        assertEquals("nothing is plugged in yet", LineValue.USE_CABLE, line(HomeMode.CABLE_ONLY).bluetooth.value)
    }

    @Test fun everyModeHasAPanel() {
        assertEquals(PanelKind.PHONES, panelFor(HomeMode.READY_PHONE))
        assertEquals(PanelKind.STEPS, panelFor(HomeMode.NOT_ANSWERING))
        assertEquals(PanelKind.REPORT, panelFor(HomeMode.FAILED))
        assertEquals(PanelKind.SESSION, panelFor(HomeMode.CONNECTED))
        HomeMode.entries.forEach { panelFor(it) }
    }

    @Test fun stepsCarryCoresTimings() {
        val link = LinkState(LinkStage.CONNECTING, Engine.CARPLAY, Transport.WIRELESS, "iPhone", 3, 4,
            stepMillis = mapOf(1 to 800L, 2 to 1_400L))
        assertEquals(listOf(StepRow(NodeState.DONE, 800), StepRow(NodeState.DONE, 1_400), StepRow(NodeState.ACTIVE, null),
            StepRow(NodeState.WAIT, null)), stepRows(link))
        assertEquals(List(4) { NodeState.DONE }, stepRows(link.copy(stage = LinkStage.CONNECTED, step = 4)).map { it.state })
    }

    @Test fun wifiMismatchNeedsBothNamesAndTheyMustDiffer() {
        fun net(joined: String?, saved: String) = com.carlink.app.ui.NetworkPreview(WirelessPath.SAME_WIFI, null, joined, saved)
        assertEquals("WPA2-Net" to "Home", wifiMismatch(net("WPA2-Net", "Home")))
        assertEquals("quotes and spaces trimmed", "WPA2-Net" to "Home", wifiMismatch(net(" WPA2-Net ", "Home ")))
        assertEquals("no Location, no name", null, wifiMismatch(net(null, "Home")))
        assertEquals(null, wifiMismatch(net("<unknown ssid>", "Home")))
        assertEquals("nothing saved", null, wifiMismatch(net("WPA2-Net", "")))
        assertEquals("same network", null, wifiMismatch(net("Home", "Home")))
        assertEquals(null, wifiMismatch(null))
    }

    @Test fun theHeroGetsTheFixAndTryAgainThePanelTheRest() {
        val (hero, panel) = splitFailureActions(failureActions(LinkProblem.CAR_HOTSPOT_OFF, WirelessPath.CAR_HOTSPOT,
            wifiDirectHere = true, canRepair = false))
        assertEquals(listOf(FailureAction.ONE_TAP_FIX, FailureAction.RETRY, FailureAction.DISMISS), hero)
        assertEquals(listOf(FailureAction.USE_DIRECT, FailureAction.DIAGNOSTICS), panel)
        // Nothing is lost between the two, and Diagnostics is always in the panel.
        LinkProblem.entries.forEach { problem ->
            listOf(true, false).forEach { repair ->
                val all = failureActions(problem, WirelessPath.WIFI_DIRECT, true, repair)
                val (h, p) = splitFailureActions(all)
                assertTrue(problem.name, h.size in 2..3 && h.last() == FailureAction.DISMISS && FailureAction.DISMISS !in p && (h + p).toSet() == all.toSet() && FailureAction.DIAGNOSTICS in p)
            }
        }
    }
}
