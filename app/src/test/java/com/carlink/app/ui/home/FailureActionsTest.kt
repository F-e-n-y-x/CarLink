package com.carlink.app.ui.home

import com.carlink.core.core.LinkProblem
import com.carlink.core.settings.WirelessPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every failure offers its fix (if any), Try again and Diagnostics. */
class FailureActionsTest {
    @Test fun everyFailureOffersTryAgainAndDiagnosticsOnce() {
        for (problem in LinkProblem.entries + listOf(null)) for (path in listOf(null, WirelessPath.WIFI_DIRECT, WirelessPath.SAME_WIFI))
            for (direct in listOf(true, false)) for (repair in listOf(true, false)) {
                val actions = failureActions(problem, path, direct, repair)
                assertEquals("$problem $path", 1, actions.count { it == FailureAction.RETRY })
                assertEquals("$problem $path", 1, actions.count { it == FailureAction.DIAGNOSTICS })
            }
    }

    @Test fun theFixLeads() {
        assertEquals(FailureAction.ONE_TAP_FIX, failureActions(LinkProblem.BLUETOOTH_OFF, null, true, false).first())
        assertEquals(FailureAction.CABLE_HELP, failureActions(LinkProblem.EXTERNAL_MODULE, null, true, false).first())
        assertEquals(FailureAction.DIAGNOSTICS, failureActions(LinkProblem.CARPLAY_AUTH_MISSING, null, true, false).first())
        assertEquals(FailureAction.USE_DIRECT, failureActions(LinkProblem.PHONE_REFUSED_WIFI, WirelessPath.SAME_WIFI, true, false).first())
        assertEquals("on Wi-Fi Direct already", FailureAction.RETRY,
            failureActions(LinkProblem.PHONE_REFUSED_WIFI, WirelessPath.WIFI_DIRECT, true, false).first())
        assertEquals(listOf(FailureAction.RETRY, FailureAction.REPAIR, FailureAction.DIAGNOSTICS),
            failureActions(LinkProblem.ENGINE, null, true, true))
    }

    @Test fun repairOnlyWhereNoOtherFixCovers() {
        assertTrue(FailureAction.REPAIR in failureActions(LinkProblem.PAIRING_LOST, null, true, true))
        assertFalse(FailureAction.REPAIR in failureActions(LinkProblem.PHONE_NOT_PAIRED, null, true, true))
        assertFalse(FailureAction.REPAIR in failureActions(LinkProblem.ENGINE, null, true, false))
    }
}
