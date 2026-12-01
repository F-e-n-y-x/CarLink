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

    @Test fun everyFailureEndsWithBackSoNoneIsADeadEnd() {
        for (problem in LinkProblem.entries + listOf(null)) for (path in listOf(null, WirelessPath.WIFI_DIRECT))
            for (repair in listOf(true, false)) {
                val all = failureActions(problem, path, true, repair)
                assertEquals("$problem", FailureAction.DISMISS, all.last())
                val (hero, panel) = splitFailureActions(all)
                assertEquals("$problem hero", FailureAction.DISMISS, hero.last())
                assertTrue("$problem hero has a way forward too", hero.size >= 2)
                assertFalse("$problem", FailureAction.DISMISS in panel)
            }
    }

    @Test fun aPhoneThatDidNotJoinOffersWifiDirectOnlyOffTheDirectPath() {
        assertEquals(FailureAction.RETRY, failureActions(LinkProblem.PHONE_DID_NOT_JOIN, WirelessPath.WIFI_DIRECT, true, false).first())
        assertEquals(FailureAction.USE_DIRECT, failureActions(LinkProblem.PHONE_DID_NOT_JOIN, WirelessPath.CAR_HOTSPOT, true, false).first())
    }

    @Test fun onAnotherKnownNetworkTheHeroOffersItDirectAndBack() {
        val all = failureActions(LinkProblem.SAME_WIFI_NOT_JOINED, null, true, false, otherWifiKnown = true)
        assertEquals(listOf(FailureAction.USE_CURRENT_WIFI, FailureAction.USE_DIRECT, FailureAction.DISMISS), splitFailureActions(all).first)
        assertFalse("trying again cannot help before a setting changes", FailureAction.RETRY in all)
        // Without a readable name the old generic actions apply.
        assertTrue(FailureAction.RETRY in failureActions(LinkProblem.SAME_WIFI_NOT_JOINED, null, true, false))
        // No Wi-Fi Direct here: the network, Android's Wi-Fi list, then Back.
        assertEquals(listOf(FailureAction.USE_CURRENT_WIFI, FailureAction.ONE_TAP_FIX, FailureAction.DISMISS),
            splitFailureActions(failureActions(LinkProblem.SAME_WIFI_NOT_JOINED, null, false, false, otherWifiKnown = true)).first)
    }

    @Test fun theFixLeads() {
        assertEquals(FailureAction.ONE_TAP_FIX, failureActions(LinkProblem.BLUETOOTH_OFF, null, true, false).first())
        assertEquals(FailureAction.CABLE_HELP, failureActions(LinkProblem.EXTERNAL_MODULE, null, true, false).first())
        assertEquals(FailureAction.DIAGNOSTICS, failureActions(LinkProblem.CARPLAY_AUTH_MISSING, null, true, false).first())
        assertEquals(FailureAction.USE_DIRECT, failureActions(LinkProblem.PHONE_REFUSED_WIFI, WirelessPath.SAME_WIFI, true, false).first())
        assertEquals("on Wi-Fi Direct already", FailureAction.RETRY,
            failureActions(LinkProblem.PHONE_REFUSED_WIFI, WirelessPath.WIFI_DIRECT, true, false).first())
        assertEquals(listOf(FailureAction.RETRY, FailureAction.REPAIR, FailureAction.DIAGNOSTICS),
            failureActions(LinkProblem.ENGINE, null, true, true).minus(FailureAction.DISMISS))
    }

    @Test fun repairOnlyWhereNoOtherFixCovers() {
        assertTrue(FailureAction.REPAIR in failureActions(LinkProblem.PAIRING_LOST, null, true, true))
        assertFalse(FailureAction.REPAIR in failureActions(LinkProblem.PHONE_NOT_PAIRED, null, true, true))
        assertFalse(FailureAction.REPAIR in failureActions(LinkProblem.ENGINE, null, true, false))
    }
}
