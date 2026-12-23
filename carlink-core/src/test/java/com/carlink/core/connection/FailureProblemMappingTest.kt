package com.carlink.core.connection

import com.carlink.core.core.LinkProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Each failure reason reaches the driver as the problem that is true, never a guess about the phone. */
class FailureProblemMappingTest {
    @Test fun aPhoneThatDidNotJoinIsNotBlamedForItsWifi() {
        assertEquals(LinkProblem.PHONE_DID_NOT_JOIN, FailureReason.PHONE_DID_NOT_JOIN.toLinkProblem())
        // Stored history from before the rename reads the same way.
        assertEquals(LinkProblem.PHONE_DID_NOT_JOIN, FailureReason.PHONE_WIFI_OFF.toLinkProblem())
    }

    @Test fun screenSideAndSpecificCausesKeepTheirOwnProblem() {
        assertEquals(LinkProblem.CAR_WIFI_SETUP_FAILED, FailureReason.WIFI_SETUP_FAILED.toLinkProblem())
        assertEquals(LinkProblem.CARPLAY_AUTH_FAILED, FailureReason.AUTHENTICATION.toLinkProblem())
        assertEquals(LinkProblem.PHONE_NOT_PAIRED, FailureReason.NOT_PAIRED.toLinkProblem())
        assertEquals(LinkProblem.VPN_CONSENT, FailureReason.VPN_CONSENT_DENIED.toLinkProblem())
        assertEquals(LinkProblem.LOCATION_OFF, FailureReason.LOCATION_OFF.toLinkProblem())
        assertEquals(LinkProblem.BLUETOOTH_OFF, FailureReason.BLUETOOTH_OFF.toLinkProblem())
        assertEquals(LinkProblem.WIFI_OFF, FailureReason.WIFI_OFF.toLinkProblem())
    }

    @Test fun onlyTheEngineReasonsReadAsAnEngineProblem() {
        assertEquals(LinkProblem.ENGINE, FailureReason.ENGINE_STOPPED.toLinkProblem())
        FailureReason.values().filter { it != FailureReason.ENGINE && it != FailureReason.ENGINE_STOPPED }.forEach {
            assertTrue("$it", it.toLinkProblem() != LinkProblem.ENGINE)
        }
    }
}
