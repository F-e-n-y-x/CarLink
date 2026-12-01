package com.carlink.core.status

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BatteryStatusTest {
    @Test fun thresholds() {
        assertEquals(BatteryLevel.NORMAL, BatteryStatus.level(21))
        assertEquals(BatteryLevel.LOW, BatteryStatus.level(20))
        assertEquals(BatteryLevel.LOW, BatteryStatus.level(11))
        assertEquals(BatteryLevel.CRITICAL, BatteryStatus.level(10))
        assertEquals(BatteryLevel.CRITICAL, BatteryStatus.level(0))
    }

    @Test fun formatting() = assertEquals("83%", BatteryStatus.text(83))

    @Test fun unknownPhoneLevelIsNoReading() {
        assertNull(BatteryStatus.phone(-1))
        assertNull(BatteryStatus.phone(null))
        assertNull(BatteryStatus.phone(101))
        assertEquals(55, BatteryStatus.phone(55)?.percent)
    }

    @Test fun carRoundsAndRejectsGarbage() {
        assertEquals(64, BatteryStatus.car(63.6, true)?.percent)
        assertEquals(true, BatteryStatus.car(63.6, true)?.charging)
        assertNull(BatteryStatus.car(null, false))
        assertNull(BatteryStatus.car(Double.NaN, false))
        assertNull(BatteryStatus.car(250.0, false))
    }

    @Test fun headUnitWithoutBatteryShowsNothing() {
        assertNull(BatteryStatus.device(50, 100, present = false, voltageMv = 4000, charging = false))
        assertNull(BatteryStatus.device(100, 100, present = true, voltageMv = 0, charging = true))
        assertNull(BatteryStatus.device(-1, 100, present = true, voltageMv = 4000, charging = false))
        assertNull(BatteryStatus.device(50, 0, present = true, voltageMv = 4000, charging = false))
    }

    @Test fun tabletReading() {
        assertEquals(BatteryReading(BatterySource.DEVICE, 72, true), BatteryStatus.device(72, 100, true, 4100, true))
        assertEquals(50, BatteryStatus.device(127, 254, true, 4100, false)?.percent)
    }

    @Test fun orderCarPhoneDeviceOneEach() {
        val out = BatteryStatus.visible(listOf(
            BatteryStatus.device(80, 100, true, 4000, false), null, BatteryStatus.phone(40), BatteryStatus.car(90.0, false), BatteryStatus.phone(10)))
        assertEquals(listOf(BatterySource.CAR, BatterySource.PHONE, BatterySource.DEVICE), out.map { it.source })
        assertEquals(40, out[1].percent)
    }
}
