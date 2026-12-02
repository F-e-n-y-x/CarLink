package com.carlink.core.connection.aa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeptGroupGraceTest {
    @Test fun theTimerOfTheLiveArmEndsTheGraceOnce() {
        val g = KeptGroupGrace()
        val gen = g.arm()
        assertTrue(g.expire(gen))
        assertFalse(g.expire(gen))
    }

    @Test fun aCancelOrANewerArmMakesAnOldTimerHarmless() {
        val g = KeptGroupGrace()
        val old = g.arm()
        assertTrue(g.cancel())
        assertFalse(g.expire(old))
        val first = g.arm()
        val second = g.arm()
        assertFalse(g.expire(first))
        assertTrue(g.expire(second))
    }

    @Test fun cancelSaysWhetherAGraceWasRunning() {
        val g = KeptGroupGrace()
        assertFalse(g.cancel())
        g.arm()
        assertTrue(g.cancel())
        assertEquals(30_000L, KeptGroupGrace.MILLIS)
    }
}
