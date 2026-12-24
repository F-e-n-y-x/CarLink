package com.carlink.app.switcher

import com.carlink.app.ui.switcher.switchCandidates
import com.carlink.core.connection.FailureReason
import com.carlink.core.connection.ProgressStage
import com.carlink.core.connection.SessionRequest
import com.carlink.core.connection.SessionState
import com.carlink.core.connection.SessionState.Phase
import com.carlink.core.core.Engine
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.PairedPhone
import com.carlink.core.settings.WirelessPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The floating switcher's show/hide rule: session state × projection in front × permission × setting. */
class SwitcherRulesTest {
    private val carPlay = SessionRequest(Engine.CARPLAY, Transport.WIRELESS, "AA:BB:CC:00:00:01", "Sara’s iPhone")
    private val androidAuto = SessionRequest(Engine.ANDROID_AUTO, Transport.USB, null, "Pixel 8")

    private fun connected(request: SessionRequest) = SessionState.Active(request, WirelessPath.WIFI_DIRECT, 1, Phase.Connected)

    private fun show(
        session: SessionState,
        front: Set<Engine> = setOf(session.engine ?: Engine.CARPLAY),
        carLinkScreen: Boolean = false,
        permission: Boolean = true,
        enabled: Boolean = true,
        panelOpen: Boolean = false,
    ) = SwitcherRules.shouldShow(session, front, carLinkScreen, permission, enabled, panelOpen)

    @Test
    fun showsOverEachEnginesOwnProjectionWhenConnected() {
        assertTrue(show(connected(carPlay), setOf(Engine.CARPLAY)))
        assertTrue(show(connected(androidAuto), setOf(Engine.ANDROID_AUTO)))
    }

    @Test
    fun hiddenWhileNotConnected() {
        val phases = listOf(
            Phase.Starting,
            Phase.Progress(2, 4, ProgressStage.HANDSHAKE),
            Phase.Retrying(2, FailureReason.LINK_TOO_WEAK),
        )
        phases.forEach { phase ->
            assertFalse(phase.toString(), show(SessionState.Active(carPlay, WirelessPath.WIFI_DIRECT, 1, phase)))
        }
        assertFalse(show(SessionState.Idle, setOf(Engine.CARPLAY, Engine.ANDROID_AUTO)))
        assertFalse(show(SessionState.Failed(carPlay, null, FailureReason.ENGINE, null), setOf(Engine.CARPLAY)))
        assertFalse(show(SessionState.Blocked(carPlay, emptyList()), setOf(Engine.CARPLAY)))
    }

    @Test
    fun hiddenWhenTheProjectionIsNotInFront() {
        assertFalse(show(connected(carPlay), emptySet()))
        // The other engine's activity in front (a stale report) is not this session's picture.
        assertFalse(show(connected(carPlay), setOf(Engine.ANDROID_AUTO)))
        assertFalse(show(connected(androidAuto), setOf(Engine.CARPLAY)))
    }

    @Test
    fun carLinksOwnScreenWins() {
        assertFalse(show(connected(carPlay), setOf(Engine.CARPLAY), carLinkScreen = true))
    }

    @Test
    fun needsPermissionAndSetting() {
        assertFalse(show(connected(carPlay), permission = false))
        assertFalse(show(connected(carPlay), enabled = false))
        assertFalse(show(connected(carPlay), permission = false, enabled = false))
    }

    @Test
    fun anOpenPanelKeepsItsButtonThroughAReconnectOrAFailure() {
        val retrying = SessionState.Active(carPlay, WirelessPath.WIFI_DIRECT, 1, Phase.Retrying(2, FailureReason.LINK_TOO_WEAK))
        val failed = SessionState.Failed(carPlay, null, FailureReason.ENGINE, null)
        assertTrue(show(retrying, panelOpen = true))
        assertTrue(show(failed, panelOpen = true))
        // Still never over CarLink's own screen, another engine's picture, or with the button turned off.
        assertFalse(show(retrying, panelOpen = true, carLinkScreen = true))
        assertFalse(show(retrying, setOf(Engine.ANDROID_AUTO), panelOpen = true))
        assertFalse(show(connected(carPlay), panelOpen = true, enabled = false))
        assertFalse(show(SessionState.Idle, panelOpen = true))
    }

    @Test
    fun thePanelWorksInAnyPhaseWhateverTheButtonSetting() {
        val starting = SessionState.Active(carPlay, null, 1, Phase.Starting)
        assertTrue(SwitcherRules.panelMayShow(starting, setOf(Engine.CARPLAY), false, true))
        assertTrue(SwitcherRules.panelMayShow(SessionState.Failed(androidAuto, null, FailureReason.ENGINE, null),
            setOf(Engine.ANDROID_AUTO), false, true))
        assertFalse(SwitcherRules.panelMayShow(starting, emptySet(), false, true))
        assertFalse(SwitcherRules.panelMayShow(starting, setOf(Engine.CARPLAY), true, true))
        assertFalse(SwitcherRules.panelMayShow(starting, setOf(Engine.CARPLAY), false, false))
        assertFalse(SwitcherRules.panelMayShow(SessionState.Blocked(carPlay, emptyList()), setOf(Engine.CARPLAY), false, true))
        assertEquals(8_000L, SwitcherRules.PANEL_IDLE_MS)
    }

    @Test
    fun everyCombination() {
        for (connectedSession in listOf(true, false)) for (inFront in listOf(true, false))
            for (permission in listOf(true, false)) for (enabled in listOf(true, false)) {
                val session = if (connectedSession) connected(carPlay)
                else SessionState.Active(carPlay, null, 1, Phase.Starting)
                val expected = connectedSession && inFront && permission && enabled
                assertEquals("$connectedSession $inFront $permission $enabled", expected,
                    show(session, if (inFront) setOf(Engine.CARPLAY) else emptySet(), permission = permission, enabled = enabled))
            }
    }

    @Test
    fun switchPromptShowsWhileASwitchIsOfferedAndPermitted() {
        assertTrue(SwitcherRules.shouldShowSwitchPrompt(androidAuto, canDrawOverlays = true))
        assertFalse(SwitcherRules.shouldShowSwitchPrompt(androidAuto, canDrawOverlays = false))
        assertFalse(SwitcherRules.shouldShowSwitchPrompt(null, canDrawOverlays = true))
        assertEquals(30_000L, SwitcherRules.SWITCH_PROMPT_TIMEOUT_MS)
    }

    @Test
    fun switchCandidatesSkipTheProjectingPhoneAndUnknownKinds() {
        val iphone = PairedPhone("AA:BB:CC:00:00:01", "Sara’s iPhone", PhoneKind.IPHONE, connected = true)
        val pixel = PairedPhone("AA:BB:CC:00:00:02", "Pixel 8", PhoneKind.ANDROID, connected = false)
        val buds = PairedPhone("AA:BB:CC:00:00:03", "Buds", PhoneKind.UNKNOWN, connected = false)
        val all = listOf(iphone, pixel, buds)
        assertEquals(listOf(pixel), switchCandidates(all, "aa:bb:cc:00:00:01", iphone.name))
        // USB sessions have no address: the name identifies the projecting phone.
        assertEquals(listOf(iphone), switchCandidates(all, null, "Pixel 8"))
        assertEquals(listOf(iphone, pixel), switchCandidates(all, null, null))
        // Same-named phones are listed with an address ending; the cable session knows only "Pixel 8".
        val listed = com.carlink.core.detect.PhonesRepository.distinguishSameNames(
            listOf(pixel, iphone, PairedPhone("AA:BB:CC:00:00:04", "Pixel 8", PhoneKind.ANDROID, connected = false)))
        assertEquals(listOf("Sara’s iPhone"), switchCandidates(listed, null, "Pixel 8", Engine.ANDROID_AUTO).map { it.name })
        // Over wireless the address tells the two apart.
        assertEquals(listOf("Pixel 8 · …00:04", "Sara’s iPhone"),
            switchCandidates(listed, "AA:BB:CC:00:00:02", "Pixel 8", Engine.ANDROID_AUTO).map { it.name }.sorted())
    }

    @Test fun controlsKeyIsClaimedOnEveryDeliveryAndTogglesOnRelease() {
        // Not learned (null, or ":aa"'s 0), or another key: the engine keeps it.
        assertEquals(null, controlsKeyToggles(null, 300, released = true))
        assertEquals(null, controlsKeyToggles(0, 0, released = true))
        assertEquals(null, controlsKeyToggles(300, 87, released = true))
        // The learned key is CarLink's on press and release; only an uncancelled release toggles the panel.
        assertEquals(false, controlsKeyToggles(300, 300, released = false))
        assertEquals(true, controlsKeyToggles(300, 300, released = true))
        assertEquals(false, controlsKeyToggles(300, 300, released = true, canceled = true))
    }

    @Test fun onePressDeliveredTwiceTogglesOnce() {
        val gate = ToggleGate()
        assertTrue(gate.accept(10_000))
        // The same press again through a broadcast or DiAuto's re-broadcast, milliseconds later.
        assertFalse(gate.accept(10_004))
        assertFalse(gate.accept(10_299))
        // The driver's next press.
        assertTrue(gate.accept(10_300))
        assertFalse(gate.accept(10_301))
        assertTrue(gate.accept(11_000))
    }
}
