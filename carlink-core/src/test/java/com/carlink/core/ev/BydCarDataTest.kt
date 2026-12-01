package com.carlink.core.ev

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BydCarDataTest {
    private fun reply(value: Int) = "Result: Parcel(00000000 %08x   '........')".format(value)

    @After fun tearDown() = BydCarData.reset()

    private val can = BydCarData.Ids.order(BydCarData.Ids.CAN)
    private val canFd = BydCarData.Ids.order(BydCarData.Ids.CANFD)

    @Test fun theProtocolPicksTheSdkAddressesFirst() {
        assertEquals(BydCarData.Ids.CAN, BydCarData.Ids.of { if (it == "getprop ro.car.protocol") "CAN\n" else null })
        assertEquals(BydCarData.Ids.CANFD, BydCarData.Ids.of { if (it == "getprop ro.car.protocol") "" else "CANFD" }) // DiLink 5 Tang
        assertNull(BydCarData.Ids.of { "" })
        assertEquals(listOf(BydCarData.Ids.CAN, BydCarData.Ids.CANFD), can)
        assertEquals(listOf(BydCarData.Ids.CANFD, BydCarData.Ids.CAN), BydCarData.Ids.order(null))
    }

    @Test fun aDiLink3TangReadsTheOutsideTemperatureFromTheAcSensor() {
        // Read on the car: everything answers -10011 except the CAN A/C sensor, 1 (the dash showed 1 °C).
        val shell: (String) -> String? = { if ("1000 i32 ${0x13B00038}" in it) reply(1) else reply(-10011) }
        assertEquals(1, BydCarData.outsideC(shell, can))
        assertEquals(1, BydCarData.outsideC(shell, canFd)) // a wrong or unknown protocol falls back
    }

    @Test fun outsideTemperatureFallsBackToTheAcSensorWhenTheInstrumentReadsZero() {
        assertEquals(-5, BydCarData.outsideC({ if ("1246769216" in it) reply(-5) else reply(9) }, canFd))
        assertEquals(9, BydCarData.outsideC({ if ("1246769216" in it) reply(0) else reply(9) }, canFd))
        assertEquals(0, BydCarData.outsideC({ if ("1246769216" in it) reply(0) else reply(200) }, canFd))
        assertNull(BydCarData.outsideC({ null }, canFd))
    }

    @Test fun stateOfHealthTriesTheProtocolsAddressFirstAndDropsNonsense() {
        val shell: (String) -> String? = { if ("1145045032" in it) reply(97) else if ("1145047080" in it) reply(88) else null }
        assertEquals(97, BydCarData.sohPercent(shell, canFd))
        assertEquals(88, BydCarData.sohPercent(shell, can))
        assertEquals(88, BydCarData.sohPercent({ if ("1145047080" in it) reply(88) else reply(-10011) }, canFd))
        assertNull(BydCarData.sohPercent({ reply(20) }, can))
    }

    @Test fun aFailedCallIsNoValue() {
        assertNull(BydCarData.int("Result: Parcel(ffffffb5 00000000 '........')"))
        assertNull(BydCarData.int("service: not found"))
    }

    @Test fun eachReadingKeepsItsTimeAndTheSohIsReadAtMostThreeTimes() {
        var sohCalls = 0
        val shell: (String) -> String? = {
            when {
                it == "getprop ro.car.protocol" -> "CAN"
                "1014" in it -> { sohCalls++; reply(20) }
                else -> reply(4)
            }
        }
        repeat(5) { BydCarData.onBatteryRead(shell, at = 1_000L + it) }
        assertEquals(BydCarData.Values(4, null, 1_004L), BydCarData.latest)
        assertEquals(6, sohCalls) // both protocols, three tries
    }

    @Test fun anUnknownProtocolStillReads() {
        BydCarData.onBatteryRead({ if ("getprop" in it) "" else reply(4) }, at = 1L)
        assertEquals(4, BydCarData.latest?.outsideC)
    }
}
