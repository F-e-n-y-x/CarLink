package com.carlink.app.ui.home

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.height
import com.carlink.app.R
import com.carlink.app.gallery.HomeFakes
import com.carlink.app.ui.NetworkPreview
import com.carlink.app.ui.theme.CarLinkTheme
import com.carlink.app.ui.theme.ThemeMode
import com.carlink.app.ui.theme.UiProfile
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkStage
import com.carlink.core.settings.ConnectionMethod
import com.carlink.core.settings.WirelessPath
import com.shilapi.xcertplay.UsbChargingCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Home after a failed connection: its words, its ways out, and a connection line that stays in view. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1382dp-h810dp-land-mdpi")
class FailureScreenTest {
    @get:Rule val rule = createComposeRule()
    private val calls = mutableListOf<String>()
    private val actions = object : HomeActions {
        override fun connectDirectOnce() { calls += "direct once" }
        override fun retryUsualWay() { calls += "usual way" }
        override fun keepWifiDirect() { calls += "keep" }
        override fun retry() { calls += "retry" }
        override fun freezeCarLink() { calls += "freeze" }
        override fun useLightPicture() { calls += "light" }
        override fun setUsbCharging(current: UsbChargingCurrent) { calls += "charging $current" }
        override fun fix(problem: LinkProblem) { calls += "fix $problem" }
        override fun setConnectionMethod(method: ConnectionMethod) { calls += "method $method" }
        override fun useWifi(method: ConnectionMethod, ssid: String, password: String, replaces: String?) { calls += "$method $ssid $password" }
        override fun dismissFailure() { calls += "back" }
        override fun reportProblem() { calls += "report" }
    }

    @Before fun wifiDirect() = shadowOf(RuntimeEnvironment.getApplication().packageManager).setSystemFeature(PackageManager.FEATURE_WIFI_DIRECT, true)

    private fun show(content: @Composable () -> Unit) = rule.setContent {
        CarLinkTheme(profile = UiProfile.CAR, themeMode = ThemeMode.DARK) { content() }
    }
    private fun ui(problem: LinkProblem, name: String = "") = FailureCases.all.first { it.problem == problem && it.name == name }.ui

    @Test fun everyProblemHasACase() =
        assertEquals(LinkProblem.entries.toSet(), FailureCases.all.mapNotNull { it.problem }.toSet())

    /** The table in docs/FAILURES.md is what the screen says. After a wanted change, copy the file this writes. */
    @Test fun theDocsTableIsWhatTheScreenSays() {
        val rows = mutableListOf<String>()
        show {
            for (case in FailureCases.all) {
                val (title, body) = heroCopy(HomeMode.FAILED, case.ui)
                val fixes = failureActionsFor(case.ui).mapNotNull { failureFix(it, case.ui, actions, HomeLocal())?.text }
                rows += "| ${case.problem ?: "(none)"}${if (case.name.isEmpty()) "" else ": " + case.name} | $title | $body | **${fixes.first()}** | ${fixes.drop(1).joinToString("; ")} |"
            }
        }
        rule.waitForIdle()
        val table = rows.distinct().joinToString("\n").filterNot { it in "\u2068\u2069" }
        val docs = listOf(File("docs/FAILURES.md"), File("../docs/FAILURES.md")).firstOrNull { it.exists() }
        File("build/failures-table.md").apply { parentFile?.mkdirs() }.writeText(table)
        assertTrue("docs/FAILURES.md differs from build/failures-table.md", docs != null && table in docs.readText())
    }

    /** #179: turning Wi-Fi off and on cannot help a stereo without Wi-Fi Direct. */
    @Test fun aStereoWithoutWifiDirectIsToldToUseItsHotspot() {
        shadowOf(RuntimeEnvironment.getApplication().packageManager).setSystemFeature(PackageManager.FEATURE_WIFI_DIRECT, false)
        var body = ""
        show { body = heroCopy(HomeMode.FAILED, ui(LinkProblem.CAR_WIFI_SETUP_FAILED, "Wi-Fi Direct")).second }
        rule.waitForIdle()
        assertEquals("This screen has no Wi-Fi Direct, so wireless needs its hotspot.", body)
    }

    @Test fun theWordsStayShort() {
        val words = mutableListOf<Pair<String, String>>()
        show { for (case in FailureCases.all) words += heroCopy(HomeMode.FAILED, case.ui) }
        rule.waitForIdle()
        for ((title, body) in words) {
            assertTrue("$title: ${title.length}", title.length <= 52)
            assertTrue("$body: ${body.length}", body.length <= 125)
        }
    }

    private fun lineInView(longer: Boolean) {
        var shown by mutableStateOf(FailureCases.all.first())
        show {
            Longer(longer) { key(shown) { HomeContent(shown.ui, actions) } }
        }
        val low = mutableListOf<String>()
        for (case in FailureCases.all) {
            shown = case
            rule.waitForIdle()
            val line = rule.onNode(hasContentDescription("Picture", substring = true)).getUnclippedBoundsInRoot()
            val room = rule.onRoot().getUnclippedBoundsInRoot().height.value - DOCK
            if (line.bottom.value > room) low += "${case.problem} ${case.name}: ${line.bottom.value - room}dp too low"
        }
        assertEquals(emptyList<String>(), low)
    }

    @Test fun theLineIsInViewAt1024x600() = lineInView(false)
    @Test @Config(qualifiers = "w1350dp-h810dp-land-mdpi") fun theLineIsInViewAt800x480() = lineInView(false)
    /** Another language needs about 30 % more room. */
    @Test @Config(qualifiers = "w1350dp-h810dp-land-mdpi") fun theLineIsInViewWithLongerTexts() = lineInView(true)

    /** What went wrong is whole in the connection line and the dock. */
    @Test @Config(qualifiers = "w1350dp-h810dp-land-mdpi") fun theLineAndDockCutNoProblem() = nothingCut(false, bluetoothProblems + listOf(
        R.string.carlink_home_line_wifi_off, R.string.carlink_home_line_hotspot_off, R.string.carlink_home_line_password,
        R.string.carlink_home_line_location_off, R.string.carlink_home_line_not_joined, R.string.carlink_home_line_phone_hotspot,
        R.string.carlink_home_line_no_link, R.string.carlink_home_line_phone_not_joined, R.string.carlink_home_line_no_start, R.string.carlink_home_line_blocked))
    /** Bluetooth's words, also in a language that needs 30 % more room. */
    @Test @Config(qualifiers = "w1350dp-h810dp-land-mdpi") fun theLineAndDockCutNoLongerBluetoothProblem() = nothingCut(true, bluetoothProblems)

    private val bluetoothProblems = listOf(R.string.carlink_home_bt_chip_module, R.string.carlink_home_bt_no_permission,
        R.string.carlink_home_line_unusable, R.string.carlink_home_bt_chip_off)

    private fun nothingCut(longer: Boolean, ids: List<Int>) {
        var shown by mutableStateOf(FailureCases.all.first())
        val words = mutableSetOf<String>()
        show { Longer(longer) { ids.forEach { words += androidx.compose.ui.res.stringResource(it) }; key(shown) { HomeContent(shown.ui, actions) } } }
        val cut = mutableSetOf<String>()
        var seen = 0
        for (case in FailureCases.all) {
            shown = case
            rule.waitForIdle()
            rule.onAllNodes(SemanticsMatcher("text") { it.config.getOrNull(SemanticsProperties.Text) != null }, useUnmergedTree = true).fetchSemanticsNodes().forEach { node ->
                val text = node.config[SemanticsProperties.Text].joinToString("")
                if (text !in words) return@forEach
                seen++
                val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                if (layouts.any { it.isLineEllipsized(0) }) cut += text
            }
        }
        assertTrue("$seen", seen >= ids.size)
        assertEquals(emptySet<String>(), cut)
    }

    /** The sentence and the blue button are about the same fix. */
    @Test fun theSentenceExplainsTheButton() {
        val wrong = mutableListOf<String>()
        show {
            for (case in FailureCases.all) {
                val body = heroCopy(HomeMode.FAILED, case.ui).second
                val main = failureActionsFor(case.ui).first()
                if (main == FailureAction.DIRECT_ONCE != ("Wi-Fi Direct" in body)) wrong += "$main: $body"
                if (main == FailureAction.CABLE_HELP && "cable" !in body) wrong += "$main: $body"
                if ("then try again" in body && main != FailureAction.RETRY) wrong += "$main: $body"
            }
        }
        rule.waitForIdle()
        assertEquals(emptyList<String>(), wrong)
    }

    /** "CarPlay starts by itself" is wrong for a phone that looks like an Android phone. */
    @Test fun theCableRowNamesWhatThePhoneLooksLike() {
        show { HomeContent(ui(LinkProblem.WRONG_PHONE_TYPE, "an Android phone set as iPhone"), actions) }
        rule.onNodeWithText("Android Auto starts by itself").assertExists()
        rule.onNodeWithText("CarPlay starts by itself").assertDoesNotExist()
    }

    @Test fun aScreenWithABrowserCanOpenTheReportItself() {
        val pm = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        val browser = android.content.ComponentName("browser", "browser.Main")
        pm.addActivityIfNotPresent(browser)
        pm.addIntentFilterForActivity(browser, android.content.IntentFilter(android.content.Intent.ACTION_VIEW).apply {
            addCategory(android.content.Intent.CATEGORY_BROWSABLE); addCategory(android.content.Intent.CATEGORY_DEFAULT); addDataScheme("https") })
        show { HomeContent(ui(LinkProblem.ENGINE), actions) }
        rule.onNodeWithText("Report this problem").performClick()
        rule.onNodeWithText("Open GitHub here").performClick()
        assertEquals("through the sheet that shows what is public", listOf("report"), calls)
        rule.onNodeWithText("Open GitHub here").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w1350dp-h810dp-land-mdpi") fun aStereoWithoutABrowserShowsOnlyTheCode() {
        show { HomeContent(ui(LinkProblem.ENGINE), actions) }
        rule.onNodeWithText("Report this problem").performClick()
        rule.onNodeWithText("Share log").assertExists()
        val code = rule.onNode(hasContentDescription("QR code that opens the problem report on GitHub")).getUnclippedBoundsInRoot()
        assertTrue("large enough to scan: ${code.height}", code.height.value >= 400)
        rule.onNodeWithText("Open GitHub here").assertDoesNotExist()
    }

    @Test fun wifiDirectIsForOnceAndTheRowsSayWhatStays() {
        show { HomeContent(ui(LinkProblem.SAME_WIFI_PHONE_HOTSPOT), actions) }
        rule.onNodeWithText("Same Wi-Fi stays your choice").assertDoesNotExist() // the blue button has no second line
        rule.onNodeWithText("Use Wi-Fi Direct once").performClick()
        rule.onNodeWithText("Back").performClick()
        assertEquals(listOf("direct once", "back"), calls)
    }

    @Test fun afterWifiDirectOnceFailedTheUsualWayIsOneTap() {
        show { HomeContent(ui(LinkProblem.PHONE_REFUSED_WIFI, "after Use Wi-Fi Direct once"), actions) }
        rule.onNodeWithText("Try Wi-Fi Direct again").performClick()
        rule.onNodeWithText("Go back to Same Wi-Fi").performClick()
        assertEquals(listOf("direct once", "usual way"), calls)
    }

    @Test fun lessChargingIsChosenRightThere() {
        show { HomeContent(ui(LinkProblem.USB, "CarPlay started and dropped"), actions) }
        rule.onNodeWithText("Choose less charging").performClick()
        rule.onNodeWithText("Low (0.5 A)").performClick()
        assertEquals(listOf("charging LOW"), calls)
    }

    @Test fun anFytStereoOpensItsCarLinkAppsPage() {
        show { HomeContent(ui(LinkProblem.EXTERNAL_MODULE, "FYT stereo with its Car Link app"), actions) }
        rule.onNodeWithText("Freeze Car Link 2.0").performClick()
        assertEquals(listOf("freeze"), calls)
    }

    @Test fun aLighterPictureIsOneTap() {
        show { HomeContent(ui(LinkProblem.PICTURE_DECODER), actions) }
        rule.onNodeWithText("Use Light picture").performClick()
        assertEquals(listOf("light"), calls)
    }

    @Test fun theReportRowWorksWithoutAReportToo() {
        show { HomeContent(ui(LinkProblem.ENGINE).copy(report = null), actions) }
        rule.onNodeWithText("Report this problem").performClick()
        assertEquals(listOf("report"), calls)
    }

    @Test fun homeOffersToKeepWifiDirect() {
        val link = HomeFakes.failed(LinkProblem.ENGINE).copy(stage = LinkStage.CONNECTED, problem = null, path = WirelessPath.WIFI_DIRECT, directOnce = true)
        show { HomeContent(HomeFakes.ui(link = link, network = NetworkPreview(WirelessPath.SAME_WIFI, null, method = ConnectionMethod.SAME_WIFI))
            .copy(message = HomeMessage.DIRECT_ONCE), actions) }
        rule.onNodeWithText("Wi-Fi Direct was used this time only. Your connection type is still Same Wi-Fi.").assertExists()
        rule.onNodeWithText("Keep using it").performClick()
        assertEquals(listOf("keep"), calls)
    }

    /** F1: the type is saved together with its password, never without. */
    @Test fun choosingSameWifiWithoutAPasswordAsksForIt() {
        show { HomeContent(HomeFakes.ui(network = NetworkPreview(WirelessPath.CAR_HOTSPOT, null, joinedSsid = "Home Wi-Fi", hotspotMissing = false)), actions,
            openSheet = HomeSheet.NETWORK) }
        rule.onNodeWithText("Same Wi-Fi").performClick()
        assertEquals(emptyList<String>(), calls)
        rule.onNode(hasSetTextAction()).performTextInput("drive2024")
        rule.onNodeWithText("Save").performClick()
        assertEquals(listOf("SAME_WIFI Home Wi-Fi drive2024"), calls)
    }

    @Test fun choosingATypeThatHasWhatItNeedsAsksNothing() {
        show { HomeContent(HomeFakes.ui(network = NetworkPreview(WirelessPath.WIFI_DIRECT, null, savedSameWifi = "Home Wi-Fi", method = ConnectionMethod.WIFI_DIRECT)),
            actions, openSheet = HomeSheet.NETWORK) }
        rule.onNodeWithText("Same Wi-Fi").performClick()
        assertEquals(listOf("method SAME_WIFI"), calls)
    }

    @Test fun aTypeAndItsWifiAreSavedInOneStep() {
        val details = com.carlink.core.settings.WifiDetails("MyCar", "drive2024")
        val before = com.carlink.core.settings.UnifiedSettings()
        val hotspot = com.carlink.app.ui.withWifi(before, ConnectionMethod.CAR_HOTSPOT, details, null)
        assertEquals(ConnectionMethod.CAR_HOTSPOT to details, hotspot.connectionMethod to hotspot.carHotspot)
        val same = com.carlink.app.ui.withWifi(before, ConnectionMethod.SAME_WIFI, details, null)
        assertEquals(ConnectionMethod.SAME_WIFI, same.connectionMethod)
        assertEquals("MyCar" to "drive2024", same.homeWifi.ssid to same.homeWifi.password)
        assertTrue(NetworkPreview(WirelessPath.WIFI_DIRECT, null, hotspotMissing = true).missesWifi(ConnectionMethod.CAR_HOTSPOT))
        val saved = NetworkPreview(WirelessPath.WIFI_DIRECT, null, savedSameWifi = "Cafe", passwordUnsure = true)
        assertTrue(saved.copy(passwordMissing = true).missesWifi(ConnectionMethod.SAME_WIFI))
        assertEquals("the driver saved it as open", false, saved.missesWifi(ConnectionMethod.SAME_WIFI))
    }

    private companion object { const val DOCK = 112 }
}

/** Every text about 30 % longer, as in German or French. */
@Composable
internal fun Longer(on: Boolean, content: @Composable () -> Unit) {
    if (!on) return content()
    val base = LocalContext.current
    val longer = androidx.compose.runtime.remember(base) { LongerContext(base) }
    CompositionLocalProvider(LocalContext provides longer, LocalResources provides longer.resources, content = content)
}

private class LongerContext(base: Context) : ContextWrapper(base) {
    @Suppress("DEPRECATION")
    private val longer = object : Resources(base.assets, base.resources.displayMetrics, base.resources.configuration) {
        override fun getText(id: Int): CharSequence = super.getText(id).toString().let { text ->
            val extra = (text.length * 0.3f).toInt()
            if (' ' in text) text + " " + "lorem ipsum dolor sit amet consectetur ".repeat(3).take(extra).trim() else text + "n".repeat(extra)
        }
    }
    override fun getResources(): Resources = longer
}
