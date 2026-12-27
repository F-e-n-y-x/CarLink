package com.carlink.app.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.carlink.app.gallery.HomeFakes
import com.carlink.app.ui.diagnostics.problemName
import com.carlink.app.ui.setup.SetupActions
import com.carlink.app.ui.setup.SetupContent
import com.carlink.app.ui.setup.SetupStep
import com.carlink.app.ui.setup.SetupUi
import com.carlink.app.ui.theme.CarLinkTheme
import com.carlink.app.ui.theme.ThemeMode
import com.carlink.app.ui.theme.UiProfile
import com.carlink.core.connection.FailureReason
import com.carlink.core.connection.PairingSession
import com.carlink.core.connection.ProblemRecord
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkNotice
import com.carlink.core.core.LinkNoticeKind
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkRecovery
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.PairedPhone
import com.carlink.core.settings.WirelessPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Fixing a phone's type from a failure or the Phones list, and failure words that name the right phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1440dp-h810dp-land-mdpi")
class PhoneTypeTest {
    @get:Rule val rule = createComposeRule()

    private val calls = mutableListOf<String>()
    private val actions = object : HomeActions {
        override fun setPhoneKind(phone: PairedPhone, kind: PhoneKind) { calls += "${phone.name} is $kind" }
        override fun connect(phone: PairedPhone) { calls += "connect ${phone.name} ${phone.kind}" }
        override fun retry() { calls += "retry" }
    }

    private fun show(content: @Composable () -> Unit) = rule.setContent {
        CarLinkTheme(profile = UiProfile.CAR, themeMode = ThemeMode.DARK) { content() }
    }

    private val s25 = PairedPhone("AA:25", "S25 Ultra", PhoneKind.IPHONE, connected = false)
    private fun failed(problem: LinkProblem, engine: Engine = Engine.CARPLAY, likely: PhoneKind? = null, failures: Int = 1) =
        LinkState(LinkStage.FAILED, engine, Transport.WIRELESS, s25.name, 1, 4, problem = problem, phoneAddress = s25.address,
            likelyKind = likely, bluetoothFailures = failures)

    @Test fun homeFixesAWrongTypeInOneTap() {
        show { HomeContent(HomeFakes.ui(link = failed(LinkProblem.WRONG_PHONE_TYPE, likely = PhoneKind.ANDROID), phones = listOf(HomeFakes.iphone, s25)), actions) }
        rule.onNodeWithText("Use Android Auto").performClick()
        assertEquals(listOf("S25 Ultra is ANDROID", "connect S25 Ultra ANDROID"), calls)
    }

    @Test fun homeFixesItTheOtherWayToo() {
        show { HomeContent(HomeFakes.ui(link = failed(LinkProblem.WRONG_PHONE_TYPE, Engine.ANDROID_AUTO, PhoneKind.IPHONE), phones = listOf(s25)), actions) }
        rule.onNodeWithText("Use CarPlay").performClick()
        assertEquals(listOf("S25 Ultra is IPHONE", "connect S25 Ultra IPHONE"), calls)
    }

    @Test fun repeatedFailuresAskForTheType() {
        show { HomeContent(HomeFakes.ui(link = failed(LinkProblem.BLUETOOTH, failures = 2), phones = listOf(s25)), actions) }
        rule.onNodeWithText("Wrong phone type?").performClick()
        rule.onNodeWithText("Android phone").performClick()
        assertEquals(listOf("S25 Ultra is ANDROID", "connect S25 Ultra ANDROID"), calls)
    }

    @Test fun thePhonesListChangesATypeWithoutConnecting() {
        show { PhonesSheet(HomeFakes.ui(phones = listOf(s25)), actions, onDismiss = { calls += "closed" }) }
        rule.onNodeWithContentDescription("Change phone type of S25 Ultra").performClick()
        rule.onNodeWithText("Android phone").performClick()
        assertEquals(listOf("S25 Ultra is ANDROID"), calls)
    }

    @Test fun aTypeThePhoneContradictsIsQuestionedOnce() {
        val iphone = PairedPhone("AA:12", "iPhone 12 mini", PhoneKind.IPHONE, connected = false, looksLike = PhoneKind.IPHONE)
        show { PhonesSheet(HomeFakes.ui(phones = listOf(iphone)), actions, onDismiss = { calls += "closed" }) }
        fun pickAndroid() {
            rule.onNodeWithContentDescription("Change phone type of iPhone 12 mini").performClick()
            rule.onNodeWithText("Android phone").performClick()
        }
        pickAndroid()
        assertEquals("nothing is saved yet", emptyList<String>(), calls)
        rule.onNodeWithText("This looks like an iPhone").assertExists()
        rule.onNodeWithText("Use CarPlay").performClick()
        pickAndroid()
        rule.onNodeWithText("Use Android Auto anyway").performClick()
        assertEquals(listOf("iPhone 12 mini is IPHONE", "iPhone 12 mini is ANDROID"), calls)
    }

    @Test fun thePhonesListSaysConnectedOnlyWhenItIs() {
        val link = androidx.compose.runtime.mutableStateOf(LinkState(LinkStage.CONNECTING, Engine.CARPLAY, Transport.WIRELESS, s25.name, 1, 4, phoneAddress = s25.address))
        show { PhonesSheet(HomeFakes.ui(link = link.value, phones = listOf(s25)), actions, onDismiss = {}) }
        rule.onNodeWithText("Connecting", substring = true).assertExists()
        rule.onNodeWithText("Connected", substring = true).assertDoesNotExist()
        link.value = link.value.copy(notice = LinkNotice(LinkNoticeKind.NOT_ANSWERING))
        rule.onNodeWithText("No answer", substring = true).assertExists()
        link.value = link.value.copy(stage = LinkStage.CONNECTED, notice = null)
        rule.onNodeWithText("Connected", substring = true).assertExists()
    }

    /** The Phones sheet closes and Home asks: one question, and a tap on Switch is the last one. */
    @Test fun anotherPhoneFromThePhonesSheetIsAskedAboutOnce() {
        val live = LinkState(LinkStage.CONNECTED, Engine.CARPLAY, Transport.WIRELESS, HomeFakes.iphone.name, phoneAddress = HomeFakes.iphone.address)
        val asked = mutableListOf<PairedPhone>()
        show {
            PhonesSheet(HomeFakes.ui(link = live, phones = listOf(HomeFakes.iphone, s25)), actions, onSwitch = { asked += it }, onDismiss = { calls += "closed" })
        }
        rule.onNodeWithText("S25 Ultra", substring = true).performClick()
        rule.onNodeWithText("Switch to", substring = true).assertDoesNotExist()
        assertEquals(listOf(s25), asked)
        assertEquals(listOf("closed"), calls)
    }

    /** F15: setup's first connection waits for a Wi-Fi password; its dialog is Home's. */
    @Test fun setupSavesAMissingWifiPassword() {
        val saved = mutableListOf<String>()
        show {
            SetupContent(SetupUi(SetupStep.CONNECT, emptyList(), null, null, pairing = PairingSession.State.Paired(s25.address, s25.name, PhoneKind.IPHONE),
                carName = "CarLink", visible = true, link = failed(LinkProblem.CAR_HOTSPOT_DETAILS_MISSING), phone = s25,
                network = com.carlink.app.ui.NetworkPreview(WirelessPath.CAR_HOTSPOT, null, savedHotspot = "MyCar")),
                object : SetupActions {
                    override fun saveWifi(hotspot: Boolean, ssid: String, password: String, replaces: String?) { saved += "$hotspot $ssid $password" }
                })
        }
        rule.onNodeWithText("Add password").performScrollTo().performClick()
        rule.onNode(hasSetTextAction()).performTextInput("drive2024")
        rule.onNodeWithText("Save").performClick()
        assertEquals(listOf("true MyCar drive2024"), saved)
    }

    /** A wrong name corrected in the dialog tells which saved network it was. */
    @Test fun aCorrectedWifiNameReplacesTheOldOne() {
        val saved = mutableListOf<String>()
        show {
            HomeContent(HomeFakes.ui(link = failed(LinkProblem.SAME_WIFI_DETAILS_MISSING), phones = listOf(s25),
                network = com.carlink.app.ui.NetworkPreview(WirelessPath.SAME_WIFI, null, savedSameWifi = "Hme")), object : HomeActions {
                override fun saveSameWifi(ssid: String, password: String, replaces: String?) { saved += "$ssid $password for $replaces" }
            })
        }
        rule.onNodeWithText("Add password").performClick()
        rule.onNodeWithText("Change network name").performClick()
        rule.onNodeWithText("Hme").performTextReplacement("Home")
        rule.onAllNodes(hasSetTextAction())[1].performTextInput("homepassword")
        rule.onNodeWithText("Save").performClick()
        assertEquals(listOf("Home homepassword for Hme"), saved)
    }

    /** CarPlay's waiting view starts Home for the Bluetooth sheet: it waits until the stereo's Bluetooth is known. */
    @Test fun theBluetoothSheetWaitsForTheProbe() {
        val asked = mutableListOf<String>()
        val ui = androidx.compose.runtime.mutableStateOf(HomeFakes.ui(phones = listOf(s25)).copy(stereo = null))
        val sheet = androidx.compose.runtime.mutableStateOf<HomeSheet?>(HomeSheet.BLUETOOTH)
        show {
            HomeContent(ui.value, object : HomeActions { override fun chooseBluetooth() { asked += "stereo known: ${ui.value.stereo != null}" } },
                openSheet = sheet.value, onSheetOpened = { sheet.value = null })
        }
        rule.waitForIdle()
        assertEquals(emptyList<String>(), asked)
        ui.value = ui.value.copy(stereo = com.carlink.core.detect.StereoBluetooth.NONE)
        rule.waitForIdle()
        assertEquals(listOf("stereo known: true"), asked)
    }

    @Test fun setupFixesAWrongTypeInOneTap() {
        val picked = mutableListOf<PhoneKind>()
        show {
            SetupContent(SetupUi(SetupStep.CONNECT, emptyList(), null, null, pairing = PairingSession.State.Paired(s25.address, s25.name, PhoneKind.IPHONE),
                carName = "CarLink", visible = true, link = failed(LinkProblem.WRONG_PHONE_TYPE, likely = PhoneKind.ANDROID), phone = s25),
                object : SetupActions { override fun setKind(kind: PhoneKind) { picked += kind } })
        }
        rule.onNodeWithText("Use Android Auto").performScrollTo().performClick()
        assertEquals(listOf(PhoneKind.ANDROID), picked)
    }

    /** Failures only one engine can have; every other one can happen to both. */
    private val onlyFor = mapOf(
        LinkProblem.CARPLAY_AUTH_MISSING to Engine.CARPLAY, LinkProblem.CARPLAY_AUTH_FAILED to Engine.CARPLAY,
        LinkProblem.MFI_CHIP_SILENT to Engine.CARPLAY,
        LinkProblem.NO_IPHONE_SELECTED to Engine.CARPLAY, LinkProblem.VPN_CONSENT to Engine.CARPLAY,
        LinkProblem.HEAD_UNIT_SERVER_OFF to Engine.ANDROID_AUTO, LinkProblem.HEAD_UNIT_SERVER_STUCK to Engine.ANDROID_AUTO,
    )
    private val otherWords = mapOf(Engine.CARPLAY to Regex("Android (Auto|phone)", RegexOption.IGNORE_CASE),
        Engine.ANDROID_AUTO to Regex("iPhone|CarPlay|Apple", RegexOption.IGNORE_CASE))

    /** #183: Android Auto failed on a Samsung and Home said "Your iPhone didn't open CarPlay over Wi-Fi". */
    @Test fun noFailureNamesTheOtherPhoneOrEngine() {
        val texts = mutableListOf<Triple<String, Engine, String>>()
        show {
            for (engine in Engine.entries) {
                for (transport in Transport.entries) for (path in WirelessPath.entries + listOf(null)) for (blocked in listOf(true, false))
                    for (denied in listOf(true, false)) for (problem in LinkProblem.entries + listOf(null)) {
                        if (problem == LinkProblem.WRONG_PHONE_TYPE || (onlyFor[problem] ?: engine) != engine) continue
                        val link = LinkState(LinkStage.FAILED, engine, transport, "Sam", problem = problem, path = path)
                        val (title, body) = failureCopy(link, null, blocked, denied)
                        texts += Triple("$problem $transport $path", engine, "$title. $body")
                    }
                val active = LinkState(LinkStage.CONNECTING, engine, Transport.WIRELESS, "Sam", 1, 4)
                val notices = LinkNoticeKind.entries.filter { it != LinkNoticeKind.TYPE_CORRECTED }.map { LinkNotice(it) } +
                    LinkRecovery.entries.map { LinkNotice(LinkNoticeKind.RECOVERING, it) } +
                    LinkProblem.entries.map { LinkNotice(LinkNoticeKind.RETRYING, reason = it) }
                // USB_DROPPING names CarPlay's own charging setting; Android Auto never gets it (LinkNoticeMappingTest).
                for (notice in notices) if (notice.kind != LinkNoticeKind.USB_DROPPING || engine == Engine.CARPLAY) for (step in 1..4)
                    texts += Triple("$notice", engine, noticeText(active.copy(notice = notice, step = step)).orEmpty())
                for (reason in FailureReason.entries) if (reason != FailureReason.AUTHENTICATION || engine == Engine.CARPLAY)
                    texts += Triple("health $reason", engine, problemName(ProblemRecord(0L, "USB", null, reason.name, null)))
            }
        }
        rule.waitForIdle()
        assertTrue(texts.size > 500)
        for ((what, engine, text) in texts) assertFalse("$engine $what: $text", otherWords.getValue(engine).containsMatchIn(text))
        for ((what, _, text) in texts) assertFalse("$what: $text", "%1" in text)
    }

    /** #183: after a failed join, a network that may be the phone's own hotspot is named, in doubt and with the way out. */
    @Test fun aNetworkThatMayBeThePhonesHotspotIsNamedAfterTheFailure() {
        val bodies = mutableListOf<String>()
        show {
            HomeContent(HomeFakes.ui(link = failed(LinkProblem.PHONE_NEVER_REACHED_CAR).copy(path = WirelessPath.SAME_WIFI)), actions)
            for (hotspot in listOf(null, "Weekend"))
                bodies += failureCopy(failed(LinkProblem.PHONE_REFUSED_WIFI, Engine.ANDROID_AUTO).copy(path = WirelessPath.SAME_WIFI, ownHotspot = hotspot)).second
        }
        rule.waitForIdle()
        assertFalse(bodies[0], "own hotspot" in bodies[0])
        assertTrue(bodies[1], "Weekend" in bodies[1] && bodies[1].startsWith("If ") && "own hotspot" in bodies[1])
    }

    /** The one failure about both: it names the phone it is and the engine to use. */
    @Test fun aWrongTypeNamesThePhoneItIsAndTheEngineToUse() {
        val copy = mutableMapOf<Engine, Pair<String, String>>()
        val notices = mutableMapOf<Engine, String?>()
        show {
            for (engine in Engine.entries) {
                copy[engine] = failureCopy(failed(LinkProblem.WRONG_PHONE_TYPE, engine))
                notices[engine] = noticeText(LinkState(LinkStage.WAITING, engine, notice = LinkNotice(LinkNoticeKind.TYPE_CORRECTED)))
            }
        }
        rule.waitForIdle()
        assertEquals("This looks like an Android phone", copy.getValue(Engine.CARPLAY).first)
        assertTrue("Use Android Auto" in copy.getValue(Engine.CARPLAY).second)
        assertEquals("This looks like an iPhone", copy.getValue(Engine.ANDROID_AUTO).first)
        assertTrue("Use CarPlay" in copy.getValue(Engine.ANDROID_AUTO).second)
        assertEquals("Connecting with Android Auto: this phone is an Android phone", notices[Engine.ANDROID_AUTO])
        assertEquals("Connecting with CarPlay: this phone is an iPhone", notices[Engine.CARPLAY])
    }
}
