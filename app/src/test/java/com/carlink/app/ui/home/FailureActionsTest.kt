package com.carlink.app.ui.home

import com.carlink.core.detect.PairedPhone
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.core.LinkState
import com.carlink.core.core.LinkStage
import com.carlink.app.R
import com.carlink.core.connection.DeviceEnvironment
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkProblem
import com.carlink.core.detect.StereoBluetooth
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
                // Missing CarPlay files: only a build with them helps, so no Try again that fails the same way.
                val retries = if (problem == LinkProblem.CARPLAY_AUTH_MISSING) 0 else 1
                assertEquals("$problem $path", retries, actions.count { it == FailureAction.RETRY })
                assertEquals("$problem $path", 1, actions.count { it == FailureAction.DIAGNOSTICS })
            }
    }

    @Test fun useWifiDirectIsNeverOfferedWhereItIsMissingOrRestartsTheStereo() {
        for (problem in LinkProblem.entries + listOf(null)) for (path in listOf(null, WirelessPath.CAR_HOTSPOT, WirelessPath.SAME_WIFI))
            for (repair in listOf(true, false)) for (other in listOf(true, false)) for (blocked in listOf(true, false)) {
                val actions = failureActions(problem, path, false, repair, other, directBlocked = blocked)
                assertFalse("$problem $path", FailureAction.USE_DIRECT in actions)
                assertEquals("$problem $path", FailureAction.DISMISS, actions.last())
                if (!blocked) assertFalse("$problem $path", FailureAction.TRY_DIRECT_AGAIN in actions)
            }
    }

    @Test fun whereTheStereoRestartedUnderWifiDirectThePanelOffersToTryItAgain() {
        // No hotspot details on Automatic: without it, Diagnostics would be the only way back to Wi-Fi Direct.
        val (hero, panel) = splitFailureActions(failureActions(LinkProblem.CAR_HOTSPOT_DETAILS_MISSING, WirelessPath.CAR_HOTSPOT, false, false,
            directBlocked = true))
        assertEquals(listOf(FailureAction.ENTER_WIFI, FailureAction.RETRY, FailureAction.DISMISS), hero)
        assertEquals(listOf(FailureAction.DIAGNOSTICS, FailureAction.TRY_DIRECT_AGAIN), panel)
        assertTrue(FailureAction.TRY_DIRECT_AGAIN in failureActions(LinkProblem.PHONE_DID_NOT_JOIN, WirelessPath.CAR_HOTSPOT, false, false,
            directBlocked = true))
        assertFalse("never the lead", failureActions(LinkProblem.PHONE_DID_NOT_JOIN, WirelessPath.CAR_HOTSPOT, false, false,
            directBlocked = true).first() == FailureAction.TRY_DIRECT_AGAIN)
        // Only where Use Wi-Fi Direct would be offered: not on Wi-Fi Direct itself, not for an unrelated failure.
        assertFalse(FailureAction.TRY_DIRECT_AGAIN in failureActions(LinkProblem.PHONE_DID_NOT_JOIN, WirelessPath.WIFI_DIRECT, false, false,
            directBlocked = true))
        assertFalse(FailureAction.TRY_DIRECT_AGAIN in failureActions(LinkProblem.PAIRING_LOST, null, false, true, directBlocked = true))
        // Where Wi-Fi Direct is offered anyway, Use Wi-Fi Direct stays and nothing is added.
        assertFalse(FailureAction.TRY_DIRECT_AGAIN in failureActions(LinkProblem.PHONE_DID_NOT_JOIN, WirelessPath.CAR_HOTSPOT, true, false,
            directBlocked = true))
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

    /** #183: on the phone's own hotspot only another connection type or network helps. */
    @Test fun onThePhonesOwnHotspotWifiDirectLeads() {
        val all = failureActions(LinkProblem.SAME_WIFI_PHONE_HOTSPOT, WirelessPath.SAME_WIFI, true, false)
        assertEquals(listOf(FailureAction.USE_DIRECT, FailureAction.RETRY, FailureAction.DISMISS), splitFailureActions(all).first)
        assertTrue("this screen's Wi-Fi list", FailureAction.ONE_TAP_FIX in splitFailureActions(all).second)
        assertEquals(listOf(FailureAction.ONE_TAP_FIX, FailureAction.RETRY, FailureAction.DISMISS),
            splitFailureActions(failureActions(LinkProblem.SAME_WIFI_PHONE_HOTSPOT, WirelessPath.SAME_WIFI, false, false)).first)
        // Where Wi-Fi Direct restarted the stereo, its one way back is offered as everywhere else.
        assertTrue(FailureAction.TRY_DIRECT_AGAIN in failureActions(LinkProblem.SAME_WIFI_PHONE_HOTSPOT, WirelessPath.SAME_WIFI, false, false,
            directBlocked = true))
    }

    /** A secured network saved without its password by mistake: Android 11 and older only show it by the phone not joining. */
    @Test fun aPhoneThatDidNotJoinAWifiWithoutAPasswordAsksForIt() {
        for (problem in listOf(LinkProblem.PHONE_REFUSED_WIFI, LinkProblem.PHONE_NEVER_REACHED_CAR, LinkProblem.PHONE_DID_NOT_JOIN)) {
            assertEquals("$problem", listOf(FailureAction.ENTER_WIFI, FailureAction.RETRY, FailureAction.DISMISS),
                splitFailureActions(failureActions(problem, WirelessPath.SAME_WIFI, true, false, passwordUnsure = true)).first)
            assertFalse("$problem, another way", FailureAction.ENTER_WIFI in
                failureActions(problem, WirelessPath.WIFI_DIRECT, true, false, passwordUnsure = true))
        }
        assertFalse(FailureAction.ENTER_WIFI in failureActions(LinkProblem.LINK_TOO_WEAK, WirelessPath.SAME_WIFI, true, false, passwordUnsure = true))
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

    @Test fun theStereoBlockedCardOffersThisScreensBluetoothOnlyThere() {
        val (hero, panel) = splitFailureActions(failureActions(LinkProblem.EXTERNAL_BLUETOOTH, null, true, false))
        assertEquals(listOf(FailureAction.CABLE_HELP, FailureAction.RETRY, FailureAction.DISMISS), hero)
        assertEquals(listOf(FailureAction.SCREEN_BLUETOOTH, FailureAction.DIAGNOSTICS), panel)
        for (problem in LinkProblem.entries - LinkProblem.EXTERNAL_BLUETOOTH)
            assertFalse("$problem", FailureAction.SCREEN_BLUETOOTH in failureActions(problem, null, true, true))
    }

    @Test fun aPhoneSilentOnTheModuleCanUseThisScreensBluetooth() {
        fun actions(over: Boolean, problem: LinkProblem = LinkProblem.PHONE_DID_NOT_ANSWER) =
            failureActions(problem, WirelessPath.WIFI_DIRECT, true, true, overModule = over)
        assertEquals(listOf(FailureAction.RETRY, FailureAction.REPAIR, FailureAction.SCREEN_BLUETOOTH, FailureAction.DIAGNOSTICS, FailureAction.DISMISS), actions(true))
        assertFalse(FailureAction.SCREEN_BLUETOOTH in actions(false))
        assertFalse(FailureAction.SCREEN_BLUETOOTH in actions(true, LinkProblem.PHONE_REFUSED_WIFI))
        fun ui(engine: Engine, transport: Transport = Transport.WIRELESS, moduleOn: Boolean = true) = com.carlink.app.gallery.HomeFakes.ui(
            link = com.carlink.core.core.LinkState(com.carlink.core.core.LinkStage.FAILED, engine, transport, problem = LinkProblem.PHONE_DID_NOT_ANSWER),
            stereo = StereoBluetooth.ZLINK_DAEMON).let { it.copy(connection = it.connection.copy(wirelessOnExternalBluetooth = moduleOn)) }
        assertTrue(ui(Engine.CARPLAY).failedOverModule)
        assertFalse("CarPlay needs the switch", ui(Engine.CARPLAY, moduleOn = false).failedOverModule)
        assertTrue(ui(Engine.ANDROID_AUTO, moduleOn = false).failedOverModule)
        assertFalse(ui(Engine.CARPLAY, Transport.USB).failedOverModule)
    }

    /** The blocked card names only the engine(s) the stereo really blocks (#129: ZJ socket blocks only CarPlay). */
    @Test fun theStereoBlockedCardNamesOnlyTheBlockedEngines() {
        val carPlayOnly = R.string.carlink_home_error_external_bt_carplay_title to R.string.carlink_home_error_external_bt_carplay_body
        val both = R.string.carlink_home_error_external_bt_title to R.string.carlink_home_error_external_bt_body
        fun copy(stereo: StereoBluetooth, moduleOn: Boolean, server: Boolean, engine: Engine) = failureCopyRes(
            LinkProblem.EXTERNAL_BLUETOOTH, engine, DeviceEnvironment.wirelessUnavailable(stereo, moduleOn, server, Engine.ANDROID_AUTO))
        // moduleOn is the default.
        assertEquals(carPlayOnly, copy(StereoBluetooth.ZJ_SOCKET, true, false, Engine.CARPLAY))
        assertEquals(carPlayOnly, copy(StereoBluetooth.EXTERNAL_UNKNOWN, true, false, Engine.CARPLAY))
        assertEquals("the daemon carries Android Auto by itself", carPlayOnly, copy(StereoBluetooth.ZLINK_DAEMON, false, false, Engine.CARPLAY))
        assertEquals(both, copy(StereoBluetooth.ZJ_SOCKET, false, false, Engine.CARPLAY))
        assertEquals(both, copy(StereoBluetooth.FYT_MODULE, false, false, Engine.CARPLAY))
        assertEquals("the head unit server needs no Bluetooth", carPlayOnly, copy(StereoBluetooth.FYT_MODULE, false, true, Engine.CARPLAY))
        // A blocked Android Auto request always means CarPlay is blocked too, so it gets the copy naming both.
        for (stereo in StereoBluetooth.entries) for (moduleOn in listOf(true, false)) for (server in listOf(true, false)) {
            if (!DeviceEnvironment.wirelessUnavailable(stereo, moduleOn, server, Engine.ANDROID_AUTO)) continue
            assertTrue("$stereo $moduleOn $server", DeviceEnvironment.wirelessUnavailable(stereo, moduleOn, server, Engine.CARPLAY))
            assertEquals("$stereo $moduleOn $server", both, copy(stereo, moduleOn, server, Engine.ANDROID_AUTO))
        }
        assertEquals("no stereo facts: naming the request's engine is always true", carPlayOnly,
            failureCopyRes(LinkProblem.EXTERNAL_BLUETOOTH, Engine.CARPLAY))
        assertEquals(both, failureCopyRes(LinkProblem.EXTERNAL_BLUETOOTH, null))
    }

    /** #154: where Android keeps apps from the stereo's Bluetooth socket, the blocked card and Home say so. */
    @Test fun aDeniedModuleSocketIsNamedOnTheBlockedCard() {
        assertEquals(R.string.carlink_home_error_external_bt_title to R.string.carlink_home_error_external_bt_denied_body,
            failureCopyRes(LinkProblem.EXTERNAL_BLUETOOTH, null, socketDenied = true))
        assertEquals(R.string.carlink_home_error_external_bt_carplay_title to R.string.carlink_home_error_external_bt_carplay_denied_body,
            failureCopyRes(LinkProblem.EXTERNAL_BLUETOOTH, Engine.CARPLAY, socketDenied = true))
        // Other problems ignore it.
        assertEquals(failureCopyRes(LinkProblem.USB, null), failureCopyRes(LinkProblem.USB, null, socketDenied = true))
        assertEquals(R.string.carlink_home_cable_only_denied_body, cableOnlyBodyRes(socketDenied = true))
        assertEquals(R.string.carlink_home_cable_only_body, cableOnlyBodyRes(socketDenied = false))
    }

    @Test fun aWrongPhoneTypeLeadsWithTheOtherEngine() {
        val (hero, panel) = splitFailureActions(failureActions(LinkProblem.WRONG_PHONE_TYPE, null, true, true, likelyKind = PhoneKind.ANDROID,
            bluetoothFailures = 3))
        assertEquals(listOf(FailureAction.USE_OTHER_TYPE, FailureAction.RETRY, FailureAction.DISMISS), hero)
        assertEquals(listOf(FailureAction.DIAGNOSTICS), panel)
    }

    @Test fun aPhoneThatNeverAnsweredOffersItsLikelyTypeOrAsks() {
        for (problem in listOf(LinkProblem.BLUETOOTH, LinkProblem.PHONE_DID_NOT_ANSWER)) {
            fun split(likely: PhoneKind?, failures: Int) =
                splitFailureActions(failureActions(problem, null, true, true, likelyKind = likely, bluetoothFailures = failures))
            assertEquals("its signals name the other type", listOf(FailureAction.RETRY, FailureAction.USE_OTHER_TYPE, FailureAction.DISMISS),
                split(PhoneKind.ANDROID, 1).first)
            assertFalse("once is no pattern", FailureAction.CHOOSE_TYPE in split(null, 1).second)
            val (hero, panel) = split(null, 2)
            assertEquals(listOf(FailureAction.RETRY, FailureAction.REPAIR, FailureAction.DISMISS), hero)
            assertEquals(listOf(FailureAction.CHOOSE_TYPE, FailureAction.DIAGNOSTICS), panel)
        }
        for (problem in LinkProblem.entries - setOf(LinkProblem.BLUETOOTH, LinkProblem.PHONE_DID_NOT_ANSWER, LinkProblem.WRONG_PHONE_TYPE)) {
            val actions = failureActions(problem, null, true, true, likelyKind = PhoneKind.ANDROID, bluetoothFailures = 5)
            assertFalse("$problem", FailureAction.USE_OTHER_TYPE in actions || FailureAction.CHOOSE_TYPE in actions)
        }
    }

    @Test fun theTypeFixIsForTheAttemptsOwnPhone() {
        val s25 = PairedPhone("AA:25", "S25", PhoneKind.IPHONE, connected = false)
        val usual = PairedPhone("AA:12", "iPhone", PhoneKind.IPHONE, connected = false)
        val link = LinkState(LinkStage.FAILED, Engine.CARPLAY, phoneName = "S25", phoneAddress = "aa:25")
        assertEquals(s25, attemptPhone(link, listOf(usual, s25)))
        assertEquals("not listed any more", "aa:25", attemptPhone(link, listOf(usual))!!.address)
        assertEquals("no phone to change", null, attemptPhone(link.copy(phoneAddress = null), listOf(usual)))
        assertEquals(PhoneKind.ANDROID, otherKind(link))
        assertEquals(PhoneKind.IPHONE, otherKind(link.copy(engine = Engine.ANDROID_AUTO)))
    }
}
