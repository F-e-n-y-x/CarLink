package com.carlink.app.ui

import com.carlink.core.connection.FailureReason
import com.carlink.core.connection.Notice
import com.carlink.core.connection.ProgressStage
import com.carlink.core.connection.SessionRequest
import com.carlink.core.connection.SessionState
import com.carlink.core.connection.SessionState.Phase
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.settings.WirelessPath
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** The list asks Bluetooth about every paired phone, on the main thread, while the engine starts: only when it can have changed. */
class PhoneListRefreshTest {
    private val request = SessionRequest(Engine.ANDROID_AUTO, Transport.WIRELESS, "AA:BB:CC:00:00:01", "Pixel 8")
    private fun active(phase: Phase, r: SessionRequest = request, notice: Notice? = null) =
        SessionState.Active(r, WirelessPath.WIFI_DIRECT, 1, phase, notice)
    private fun changes(vararg states: SessionState) = runBlocking { states.asList().asFlow().phoneListChanges().toList() }

    @Test fun theStepsOfAStartDoNotReadTheListAgain() {
        val seen = changes(SessionState.Idle, active(Phase.Starting),
            active(Phase.Progress(1, 4, ProgressStage.WAITING_FOR_PHONE)),
            active(Phase.Progress(2, 4, ProgressStage.HANDSHAKE)),
            active(Phase.Retrying(1, FailureReason.LINK_TOO_WEAK)),
            active(Phase.Retrying(2, FailureReason.LINK_TOO_WEAK)),
            active(Phase.Progress(4, 4, ProgressStage.STARTING_PROJECTION)).copy(path = WirelessPath.CAR_HOTSPOT, attempt = 2),
            active(Phase.Connected))
        assertEquals("idle, started, connected", 3, seen.size)
    }

    @Test fun aPhoneThatSaysItsNameOrIsAnotherOneDoes() {
        val connected = active(Phase.Connected)
        assertEquals(3, changes(connected, connected.copy(request = request.copy(phoneName = "Sara's Pixel")),
            connected.copy(request = request.copy(phoneAddress = "AA:BB:CC:00:00:02", phoneName = "Sara's Pixel"))).size)
    }

    @Test fun theEndOfASessionDoes() {
        assertEquals(3, changes(active(Phase.Connected),
            SessionState.Failed(request, WirelessPath.WIFI_DIRECT, FailureReason.LINK_TOO_WEAK, null), SessionState.Idle).size)
    }
}
