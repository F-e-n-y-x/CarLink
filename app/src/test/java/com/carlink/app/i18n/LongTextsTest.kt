package com.carlink.app.i18n

import android.content.ComponentName
import android.content.res.Resources
import android.graphics.Bitmap
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import com.carlink.app.gallery.GalleryEntry
import com.carlink.app.gallery.galleryEntries
import com.carlink.app.gallery.captureWindows
import com.carlink.app.ui.measureDialogsOnce
import com.carlink.app.ui.theme.CarLinkTheme
import com.carlink.app.ui.theme.ThemeMode
import com.carlink.app.ui.theme.UiProfile
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Shows CarLink's texts longer when [longer]; its dialogs and sheets take their texts from it too. */
class LongTextsActivity : ComponentActivity() {
    var longer = false
    private val pseudo by lazy { PseudoResources(super.getResources()) }
    override fun getResources(): Resources = if (longer) pseudo else super.getResources()
}

/**
 * Home, a failure, setup and Settings on the two small head-unit screens with texts about 30 % longer
 * ([PseudoResources]): no text may be cut off or broken inside a word that is whole in English.
 * Set the environment variable CARLINK_LONG_TEXTS_DIR to a folder to get the pictures too.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class LongTextsTest {
    private val compose = createAndroidComposeRule<LongTextsActivity>()

    /** The test's own activity is in no manifest. */
    private val registered = object : ExternalResource() {
        override fun before() {
            shadowOf(RuntimeEnvironment.getApplication().packageManager)
                .addActivityIfNotPresent(ComponentName(RuntimeEnvironment.getApplication(), LongTextsActivity::class.java))
        }
    }
    @get:Rule val rules: RuleChain = RuleChain.outerRule(registered).around(compose)

    private var shown by mutableStateOf<Pair<GalleryEntry, Boolean>?>(null)

    @Before fun stillPictures() {
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        compose.mainClock.autoAdvance = false
    }

    @Config(qualifiers = "w1024dp-h600dp-land-mdpi")
    @Test fun at1024x600() = check("1024x600")

    @Config(qualifiers = "w800dp-h480dp-land-mdpi")
    @Test fun at800x480() = check("800x480")

    private fun check(screen: String) {
        compose.setContent {
            shown?.let { (entry, longer) ->
                key(entry, longer) { CarLinkTheme(UiProfile.CAR, ThemeMode.DARK, liteRendering = true) { entry.content() } }
            }
        }
        val names = galleryEntries.map { "${it.area}/${it.name}" }
        assertEquals("not in the gallery any more", emptyList<String>(), (screens - names.toSet()).toList())
        // Every failure: each has its own sentence, blue button and rows.
        val broken = galleryEntries.filter { "${it.area}/${it.name}" in screens || it.area == "home" && it.name.startsWith("failed-") }.flatMap { entry ->
            val english = damaged(entry, longer = false, screen)
            damaged(entry, longer = true, screen).filter { (text, _) -> english.none { PseudoResources.lengthen(it.first) == text } }
                .map { (text, how) -> "${entry.area}/${entry.name}: $how: $text" }
        }.distinct().filter { line -> known.none { it in line } }
        assertEquals("$screen: ${broken.size} texts do not fit\n" + broken.joinToString("\n") + "\n", emptyList<String>(), broken)
    }

    /** The texts of [entry] that are cut off or broken inside a word, and how. */
    private fun damaged(entry: GalleryEntry, longer: Boolean, screen: String): List<Pair<String, String>> {
        compose.activity.longer = longer
        shown = entry to longer
        repeat(4) {
            compose.mainClock.advanceTimeBy(500)
            if ("${entry.area}/${entry.name}" in fieldDialogs) compose.measureDialogsOnce()
            compose.waitForIdle()
        }
        System.getenv("CARLINK_LONG_TEXTS_DIR")?.let { dir ->
            lateinit var bitmap: Bitmap
            compose.runOnUiThread { bitmap = captureWindows() }
            File(dir).apply { mkdirs() }.resolve("${entry.area}_${entry.name}_${screen}_${if (longer) "long" else "english"}.png")
                .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .fetchSemanticsNodes().flatMap { node ->
                mutableListOf<TextLayoutResult>().also { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) }
            }
        return texts.mapNotNull { layout ->
            val text = layout.layoutInput.text.text
            val lines = 0 until layout.lineCount
            when {
                lines.any(layout::isLineEllipsized) || layout.multiParagraph.didExceedMaxLines -> text to "cut off"
                layout.multiParagraph.height > layout.size.height + 2 -> text to "taller than its place"
                lines.any { layout.getLineRight(it) - layout.getLineLeft(it) > layout.size.width + 2 } -> text to "wider than its place"
                lines.map { layout.getLineEnd(it) }.any { it in 1 until text.length && text[it - 1].isLetter() && text[it].isLetter() } -> text to "broken inside a word"
                else -> null
            }
        }
    }

    private companion object {
        /** Home, setup and Settings states that show most of the texts; gallery "area/name". */
        val screens = setOf(
            "home/ready-no-phone", "home/ready-phone", "home/connecting-steps", "home/connecting-notice-wifi", "home/connected-carplay",
            "home/ready-overlay-ask", "home/ready-message", "home/cable-only-iphone", "home/sheet-phones", "home/dialog-phone-type",
            "home/sheet-network", "home/dialog-forget-repair", "home/dialog-wifi-password",
            "setup/hello", "setup/device-car", "setup/allow", "setup/pair-iphone", "setup/pair-cable", "setup/connect-iphone", "setup/done",
            "settings/root", "settings/connection-advanced", "settings/connection-external-module", "settings/display", "settings/display-schedule",
            "settings/display-advanced", "settings/sound", "settings/sound-advanced-carplay", "settings/car-brand", "settings/navigation-battery",
            "settings/general", "settings/general-lab", "settings/sheet-levels", "settings/sheet-connection-method", "settings/sheet-hotspot",
            "settings/sheet-wheel-keys", "settings/dialog-restore", "settings/sheet-language",
            "diagnostics/idle", "about/main",
        )

        /** Dialogs with a text field, which need [measureDialogsOnce]. */
        val fieldDialogs = setOf("home/dialog-wifi-password")

        /** Does not fit yet, with the reason. */
        val known = listOf(
            // Home's journey strip and dock (HomeFlowUi.kt) give each stop one line.
            "home/ready-no-phone: cut off: " + PseudoResources.lengthen("No phone yet"),
            // The card beside Home gives the reason two lines (HomeFlowUi.kt).
            // One line under each stop; their translator comments give the length. The network stop also has the network's name in it.
            "cut off: " + PseudoResources.lengthen("Own hotspot"), "cut off: " + PseudoResources.lengthen("Hotspot off"),
            "cut off: " + PseudoResources.lengthen("Location off"), "\u2069 · " + PseudoResources.lengthen("fastest"),
            "home/ready-overlay-ask: cut off: " + PseudoResources.lengthen("Its button needs Display over other apps"),
        )
    }
}
