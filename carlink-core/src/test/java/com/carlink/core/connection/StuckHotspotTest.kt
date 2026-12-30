package com.carlink.core.connection

import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.settings.WirelessPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StuckHotspotTest {
    private fun active(engine: Engine = Engine.CARPLAY, path: WirelessPath? = WirelessPath.CAR_HOTSPOT,
        phase: SessionState.Phase = SessionState.Phase.Starting) =
        SessionState.Active(SessionRequest(engine, Transport.WIRELESS, "AA:BB", "iPhone"), path, 1, phase)

    private var enabled = true
    private var permitted = true
    private var provenStart = true
    private var state: SessionState = active()
    private var restarts = 0
    private val log = mutableListOf<String>()
    private val hotspot = StuckHotspot({ enabled }, { state }, { permitted }, { provenStart }, { restarts++; true }, log::add)

    @Test fun oncePerStart() {
        hotspot.newStart()
        assertTrue(hotspot.restart { false })
        assertFalse(hotspot.restart { false })
        assertEquals(1, restarts)
        hotspot.newStart()
        assertTrue(hotspot.restart { false })
        assertEquals(2, restarts)
    }

    @Test fun neverWithTheSettingOffOrWithoutAWayBack() {
        hotspot.newStart()
        enabled = false
        assertFalse(hotspot.restart { false })
        enabled = true; permitted = false
        assertFalse(hotspot.restart { false })
        permitted = true; provenStart = false
        assertFalse(hotspot.restart { false })
        assertEquals(0, restarts)
        assertEquals(3, log.size)
        // A refusal does not use up the start's one restart.
        provenStart = true
        assertTrue(hotspot.restart { false })
    }

    @Test fun onlyWhileACarPlayStartWaitsForTheCarHotspot() {
        hotspot.newStart()
        for (other in listOf(SessionState.Idle, active(engine = Engine.ANDROID_AUTO), active(path = WirelessPath.WIFI_DIRECT),
            active(phase = SessionState.Phase.Connected))) {
            state = other
            assertFalse(hotspot.restart { false })
        }
        assertEquals(0, restarts)
    }
}
