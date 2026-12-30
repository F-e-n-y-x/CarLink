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

/** Every failure leads with its most likely fix and offers something else than a repeat. */
class FailureActionsTest {
    private val repeats = setOf(FailureAction.RETRY, FailureAction.USUAL_WAY)
    private val problems = LinkProblem.entries + listOf(null)
    private fun facts(problem: LinkProblem?): List<FailureFacts> = buildList {
        for (path in WirelessPath.entries + listOf(null)) for (transport in Transport.entries + listOf(null)) for (bits in 0 until 128) {
            fun bit(i: Int) = bits and (1 shl i) != 0
            add(FailureFacts(problem, path, transport, wifiDirectHere = bit(0), directBlocked = !bit(0) && bit(1), directOnce = bit(2) && transport == Transport.WIRELESS,
                canRepair = bit(3), otherWifiKnown = bit(4), passwordUnsure = bit(4), likelyKind = PhoneKind.ANDROID.takeIf { bit(5) }, bluetoothFailures = if (bit(3)) 2 else 0,
                overModule = bit(6), lessCharging = bit(5), lightPicture = bit(6), carLinkApp = bit(4), canGoWireless = bit(6)))
        }
    }

    @Test fun noFailureIsADeadEndOrOnlyARepeat() {
        for (problem in problems) for (f in facts(problem)) {
            val actions = failureActions(f)
            assertTrue("$f offers another way: $actions", actions.any { it !in repeats })
            assertEquals("$f", actions.distinct(), actions)
            assertTrue("$f fits: $actions", actions.size in 2..5)
        }
    }

    @Test fun wifiDirectIsNeverOfferedWhereItJustFailedOrRestartsTheStereo() {
        for (problem in problems) for (f in facts(problem)) {
            val actions = failureActions(f)
            if (!f.wifiDirectHere || f.path == WirelessPath.WIFI_DIRECT || f.directOnce || f.transport != Transport.WIRELESS)
                assertFalse("$f", FailureAction.DIRECT_ONCE in actions)
            if (!f.directBlocked) assertFalse("$f", FailureAction.TRY_DIRECT_AGAIN in actions)
            assertFalse("$f never leads", actions.first() == FailureAction.TRY_DIRECT_AGAIN)
        }
    }

    private fun actions(problem: LinkProblem?, path: WirelessPath? = WirelessPath.SAME_WIFI, change: FailureFacts.() -> FailureFacts = { this }) =
        failureActions(FailureFacts(problem, path).change())

    @Test fun tryAgainIsMissingWhereItCannotHelp() {
        for (problem in listOf(LinkProblem.CARPLAY_AUTH_MISSING, LinkProblem.SAME_WIFI_DETAILS_MISSING, LinkProblem.CAR_HOTSPOT_DETAILS_MISSING,
            LinkProblem.SAME_WIFI_PHONE_HOTSPOT, LinkProblem.EXTERNAL_BLUETOOTH)) assertFalse("$problem", FailureAction.RETRY in actions(problem))
        assertFalse(FailureAction.RETRY in actions(LinkProblem.SAME_WIFI_NOT_JOINED) { copy(otherWifiKnown = true) })
    }

    @Test fun theFixLeads() {
        fun first(problem: LinkProblem?, path: WirelessPath? = WirelessPath.SAME_WIFI, change: FailureFacts.() -> FailureFacts = { this }) = actions(problem, path, change).first()
        assertEquals(FailureAction.ONE_TAP_FIX, first(LinkProblem.BLUETOOTH_OFF))
        assertEquals(FailureAction.DIRECT_ONCE, first(LinkProblem.PHONE_REFUSED_WIFI))
        assertEquals("on Wi-Fi Direct already", FailureAction.RETRY, first(LinkProblem.PHONE_REFUSED_WIFI, WirelessPath.WIFI_DIRECT))
        assertEquals(FailureAction.DIRECT_ONCE, first(LinkProblem.SAME_WIFI_PHONE_HOTSPOT))
        assertEquals("no Wi-Fi Direct: another network", FailureAction.ONE_TAP_FIX, first(LinkProblem.SAME_WIFI_PHONE_HOTSPOT) { copy(wifiDirectHere = false) })
        assertEquals(FailureAction.USE_CURRENT_WIFI, first(LinkProblem.SAME_WIFI_NOT_JOINED) { copy(otherWifiKnown = true) })
        assertEquals(FailureAction.CAR_LINK_APP, first(LinkProblem.EXTERNAL_MODULE) { copy(carLinkApp = true) })
        assertEquals(FailureAction.CABLE_HELP, first(LinkProblem.EXTERNAL_MODULE))
        assertEquals(FailureAction.FREE_WIFI_DIRECT, first(LinkProblem.WIFI_DIRECT_TAKEN, WirelessPath.WIFI_DIRECT))
        assertEquals(FailureAction.LIGHT_PICTURE, first(LinkProblem.PICTURE_DECODER))
        assertEquals(FailureAction.PICTURE_SETTINGS, first(LinkProblem.PICTURE_DECODER) { copy(lightPicture = true) })
        assertEquals(FailureAction.LESS_CHARGING, first(LinkProblem.USB, null) { copy(transport = Transport.USB, lessCharging = true) })
        assertEquals(FailureAction.USE_OTHER_TYPE, first(LinkProblem.WRONG_PHONE_TYPE))
    }

    /** A secured network saved without its password by mistake: Android 11 and older only show it by the phone not joining. */
    @Test fun aPhoneThatDidNotJoinAWifiWithoutAPasswordAsksForIt() {
        for (problem in listOf(LinkProblem.PHONE_REFUSED_WIFI, LinkProblem.PHONE_NEVER_REACHED_CAR, LinkProblem.PHONE_DID_NOT_JOIN)) {
            assertEquals("$problem", FailureAction.ENTER_WIFI, actions(problem) { copy(passwordUnsure = true) }.first())
            assertTrue("$problem, a saved password may be wrong", FailureAction.ENTER_WIFI in actions(problem, WirelessPath.CAR_HOTSPOT))
            assertFalse("$problem, Wi-Fi Direct has none", FailureAction.ENTER_WIFI in actions(problem, WirelessPath.WIFI_DIRECT) { copy(passwordUnsure = true) })
        }
    }

    /** Automatic tried Wi-Fi Direct first and the car hotspot after it: Wi-Fi Direct is not a new way then. */
    @Test fun wifiDirectThatWasTriedBeforeTheLastPathIsNotOffered() {
        val tried = listOf(WirelessPath.WIFI_DIRECT, WirelessPath.CAR_HOTSPOT)
        for (problem in problems) assertFalse("$problem", FailureAction.DIRECT_ONCE in actions(problem, WirelessPath.CAR_HOTSPOT) { copy(tried = tried) })
        for (problem in listOf(LinkProblem.PHONE_REFUSED_WIFI, LinkProblem.PHONE_NEVER_REACHED_CAR, LinkProblem.PHONE_DID_NOT_JOIN))
            assertEquals("$problem", FailureAction.RETRY, actions(problem, WirelessPath.CAR_HOTSPOT) { copy(tried = tried) }.first())
    }

    /** #179: Wi-Fi Direct picked by hand on a stereo that has none. */
    @Test fun aScreenWithoutWifiDirectIsNotSentToItsWifiSettings() {
        val none = actions(LinkProblem.CAR_WIFI_SETUP_FAILED, WirelessPath.WIFI_DIRECT) { copy(wifiDirectHere = false) }
        assertEquals("the next try goes on to the hotspot", FailureAction.RETRY, none.first())
        assertFalse(FailureAction.WIFI_SETTINGS in none)
        assertEquals(FailureAction.WIFI_SETTINGS, actions(LinkProblem.CAR_WIFI_SETUP_FAILED, WirelessPath.WIFI_DIRECT).first())
    }

    @Test fun afterWifiDirectOnceTheUsualWayIsOffered() {
        for (problem in listOf(LinkProblem.PHONE_REFUSED_WIFI, LinkProblem.PHONE_DID_NOT_ANSWER, LinkProblem.CAR_WIFI_SETUP_FAILED, LinkProblem.WIFI_OFF, null))
            assertTrue("$problem", FailureAction.USUAL_WAY in actions(problem, WirelessPath.WIFI_DIRECT) { copy(directOnce = true) })
    }

    @Test fun repairOnlyWhereNoOtherFixCovers() {
        assertTrue(FailureAction.REPAIR in actions(LinkProblem.PAIRING_LOST) { copy(canRepair = true) })
        assertFalse(FailureAction.REPAIR in actions(LinkProblem.PHONE_NOT_PAIRED) { copy(canRepair = true) })
        assertFalse(FailureAction.REPAIR in actions(LinkProblem.ENGINE))
    }

    @Test fun thisScreensBluetoothIsOfferedOnlyWhereTheModuleWasUsed() {
        for (problem in listOf(LinkProblem.EXTERNAL_BLUETOOTH, LinkProblem.EXTERNAL_MODULE)) assertTrue("$problem", FailureAction.SCREEN_BLUETOOTH in actions(problem))
        assertTrue(FailureAction.SCREEN_BLUETOOTH in actions(LinkProblem.PHONE_DID_NOT_ANSWER) { copy(overModule = true) })
        for (problem in problems - setOf(LinkProblem.EXTERNAL_BLUETOOTH, LinkProblem.EXTERNAL_MODULE)) assertFalse("$problem", FailureAction.SCREEN_BLUETOOTH in actions(problem))
    }

    @Test fun whichFailuresWentOverTheModule() {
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

    @Test fun aPhoneThatNeverAnsweredOffersItsLikelyTypeOrAsks() {
        for (problem in listOf(LinkProblem.BLUETOOTH, LinkProblem.PHONE_DID_NOT_ANSWER)) {
            assertEquals("its signals name the other type", FailureAction.USE_OTHER_TYPE, actions(problem) { copy(likelyKind = PhoneKind.ANDROID) }[1])
            assertFalse("once is no pattern", FailureAction.CHOOSE_TYPE in actions(problem) { copy(bluetoothFailures = 1) })
            assertTrue(FailureAction.CHOOSE_TYPE in actions(problem) { copy(bluetoothFailures = 2, canRepair = true, overModule = true) })
        }
        for (problem in problems - setOf(LinkProblem.BLUETOOTH, LinkProblem.PHONE_DID_NOT_ANSWER, LinkProblem.WRONG_PHONE_TYPE)) {
            val all = actions(problem) { copy(likelyKind = PhoneKind.ANDROID, bluetoothFailures = 5) }
            assertFalse("$problem", FailureAction.USE_OTHER_TYPE in all || FailureAction.CHOOSE_TYPE in all)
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
