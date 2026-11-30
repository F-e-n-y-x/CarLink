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

    @Test fun outsideTemperatureFallsBackToTheAcSensorWhenTheInstrumentReadsZero() {
        assertEquals(-5, BydCarData.outsideC { if ("1246769216" in it) reply(-5) else reply(9) })
        assertEquals(9, BydCarData.outsideC { if ("1246769216" in it) reply(0) else reply(9) })
        assertEquals(0, BydCarData.outsideC { if ("1246769216" in it) reply(0) else reply(200) })
        assertNull(BydCarData.outsideC { null })
    }

    @Test fun stateOfHealthTriesTheSongPlusIdAndDropsNonsense() {
        assertEquals(97, BydCarData.sohPercent { if ("1145045032" in it) reply(97) else reply(80) })
        assertEquals(88, BydCarData.sohPercent { if ("1145045032" in it) reply(65535) else reply(88) })
        assertNull(BydCarData.sohPercent { reply(20) })
    }

    @Test fun aFailedCallIsNoValue() {
        assertNull(BydCarData.int("Result: Parcel(ffffffb5 00000000 '........')"))
        assertNull(BydCarData.int("service: not found"))
    }

    @Test fun eachReadingKeepsItsTimeAndTheSohIsReadAtMostThreeTimes() {
        var sohCalls = 0
        val shell: (String) -> String? = { if ("1014" in it) { sohCalls++; reply(20) } else reply(4) }
        repeat(5) { BydCarData.onBatteryRead(shell, at = 1_000L + it) }
        assertEquals(BydCarData.Values(4, null, 1_004L), BydCarData.latest)
        assertEquals(6, sohCalls) // two ids, three tries
    }
}
