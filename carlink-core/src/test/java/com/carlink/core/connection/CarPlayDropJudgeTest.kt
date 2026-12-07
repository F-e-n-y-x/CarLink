package com.carlink.core.connection

import com.carlink.core.connection.CarPlayDropJudge.Evidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlayDropJudgeTest {
    @Test fun bluetoothStillLinkedMeansReconnect() {
        assertTrue(CarPlayDropJudge.judge(Evidence(bluetoothLinked = true)).weak)
    }

    @Test fun bothRadiosGoneWithNoHistoryMeansTheDriverLeft() {
        val v = CarPlayDropJudge.judge(Evidence(bluetoothLinked = false))
        assertFalse(v.why, v.weak)
    }

    @Test fun anEarlierWifiDropoutMeansAnEdgeOfRangeLink() {
        val v = CarPlayDropJudge.judge(Evidence(bluetoothLinked = false, dropouts = 2))
        assertTrue(v.why, v.weak)
        assertTrue(v.why, "2x" in v.why)
    }

    @Test fun aPoorSignalReadingBeatsEverythingElse() {
        assertTrue(CarPlayDropJudge.judge(Evidence(false, 0, rssiDbm = -78)).weak)
        assertTrue(CarPlayDropJudge.judge(Evidence(false, 0, rssiDbm = -77)).weak)
    }

    @Test fun aGoodSignalAndNoBluetoothMeansTheDriverTookThePhone() {
        // Even with earlier drop-outs: a reading is stronger evidence than the history.
        assertFalse(CarPlayDropJudge.judge(Evidence(false, 3, rssiDbm = -60)).weak)
        assertTrue(CarPlayDropJudge.judge(Evidence(true, 0, rssiDbm = -60)).weak)
        assertEquals(-77, CarPlayDropJudge.POOR_RSSI_DBM)
    }
}
