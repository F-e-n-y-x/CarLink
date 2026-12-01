package com.carlink.core.connection

import com.carlink.core.settings.WirelessPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SwitchJoinPolicyTest {
    private fun decide(prev: WirelessPath?, ago: Long, path: WirelessPath?, usual: Long) =
        SwitchJoinPolicy.decide(prev, ago, path, usual)

    @Test fun theSamePathKeepsThePhonesUsualDeadline() {
        val d = decide(WirelessPath.WIFI_DIRECT, 5_000, WirelessPath.WIFI_DIRECT, 15_000)
        assertEquals(15_000L, d.deadlineMillis)
        assertNull(d.switchedFrom)
    }

    @Test fun aTypeSwitchAllowsAtLeastTheFloorAndHalfAgainOnASlowPhone() {
        assertEquals(25_000L, decide(WirelessPath.SAME_WIFI, 5_000, WirelessPath.WIFI_DIRECT, 15_000).deadlineMillis)
        assertEquals(30_000L, decide(WirelessPath.SAME_WIFI, 5_000, WirelessPath.WIFI_DIRECT, 20_000).deadlineMillis)
        assertEquals(WirelessPath.SAME_WIFI, decide(WirelessPath.SAME_WIFI, 5_000, WirelessPath.WIFI_DIRECT, 20_000).switchedFrom)
    }

    @Test fun theDeadlineIsCappedAndNeverBelowTheUsualOne() {
        assertEquals(45_000L, decide(WirelessPath.SAME_WIFI, 0, WirelessPath.WIFI_DIRECT, 40_000).deadlineMillis)
        assertEquals(50_000L, decide(WirelessPath.SAME_WIFI, 0, WirelessPath.WIFI_DIRECT, 50_000).deadlineMillis)
    }

    @Test fun anOldSessionOrNoHistoryIsNotASwitch() {
        assertNull(decide(WirelessPath.SAME_WIFI, SwitchJoinPolicy.WINDOW_MILLIS + 1, WirelessPath.WIFI_DIRECT, 15_000).switchedFrom)
        assertNull(decide(null, 0, WirelessPath.WIFI_DIRECT, 15_000).switchedFrom)
        assertNull(decide(WirelessPath.SAME_WIFI, 0, null, 15_000).switchedFrom)
    }
}
