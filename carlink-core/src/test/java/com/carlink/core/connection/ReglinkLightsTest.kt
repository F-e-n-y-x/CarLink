package com.carlink.core.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReglinkLightsTest {
    @Test fun dayModeIsTheStereoDayAndNightIsItsInverse() {
        assertEquals(false, ReglinkLights.nightFromDayMode(true)) // day_mode true = the stereo is in day
        assertEquals(true, ReglinkLights.nightFromDayMode(false)) // headlights/ILL on
    }

    @Test fun theAutoNaviHeadlightExtraMeansDayOneNightZero() {
        assertEquals(false, ReglinkLights.nightFromHeadlightState(1))
        assertEquals(true, ReglinkLights.nightFromHeadlightState(0))
        assertNull(ReglinkLights.nightFromHeadlightState(-1))
        assertNull(ReglinkLights.nightFromHeadlightState(2))
    }
}
