package com.carlink.core.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlayRedialTest {
    @Test fun pausesFiveSecondsThenFifteenAfterTwoMinutes() {
        assertEquals(5_000L, CarPlayRedial.pauseMillis(0))
        assertEquals(5_000L, CarPlayRedial.pauseMillis(119_999))
        assertEquals(15_000L, CarPlayRedial.pauseMillis(120_000))
        assertEquals(15_000L, CarPlayRedial.pauseMillis(285_000))
    }

    @Test fun stopsWhenTheNextAttemptWouldStartAfterTheWindow() {
        assertNull(CarPlayRedial.pauseMillis(285_001))
        assertNull(CarPlayRedial.pauseMillis(300_000))
        assertNull(CarPlayRedial.pauseMillis(10_000_000))
    }

    @Test fun theTotalNumberOfPausesIsBounded() {
        var t = 0L
        var n = 0
        while (true) { t += CarPlayRedial.pauseMillis(t) ?: break; n++ }
        assertTrue("$n pauses", n in 24..60)
        assertTrue(t <= CarPlayRedial.WINDOW_MILLIS)
    }

    @Test fun homeSaysHowLongItKeepsTrying() {
        assertEquals("the iPhone dropped; trying again for up to 5 more minutes", CarPlayRedial.detail(0))
        assertEquals("the iPhone dropped; trying again for up to 4 more minutes", CarPlayRedial.detail(61_000))
        assertEquals("the iPhone dropped; trying again for up to 1 more minute", CarPlayRedial.detail(290_000))
        assertEquals("the iPhone dropped; trying again for up to 1 more minute", CarPlayRedial.detail(400_000))
    }
}
