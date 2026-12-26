package com.carlink.app.ui.setup

import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.carlink.app.R
import com.carlink.app.ui.theme.CarLinkTheme
import com.carlink.app.ui.theme.ThemeMode
import com.carlink.app.ui.theme.UiProfile
import com.carlink.core.connection.PairingSession
import com.carlink.core.core.LinkState
import com.carlink.core.settings.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The first setup's language screen. Slovenian stands for "a translation the app ships". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1440dp-h810dp-land-mdpi")
class LanguageScreenTest {
    @get:Rule val rule = createComposeRule()

    private val picked = mutableListOf<String>()
    private var continued = 0

    private fun show(language: String) = rule.setContent {
        CarLinkTheme(profile = UiProfile.CAR, themeMode = ThemeMode.DARK) {
            SetupContent(SetupUi(SetupStep.LANGUAGE, emptyList(), null, null, pairing = PairingSession.State.Waiting("CarLink"),
                carName = "CarLink", visible = true, link = LinkState.Idle, phone = null, pickedLanguage = language,
                languages = listOf("en", "sl")),
                object : SetupActions {
                    override fun pickLanguage(tag: String) { picked += tag }
                    override fun next() { continued++ }
                })
        }
    }

    private fun text(language: String, id: Int) = AppLanguage.preview(RuntimeEnvironment.getApplication(), language).getString(id)

    @Test fun englishIsOfferedAndOtherLanguagesCanBePicked() {
        show("en")
        rule.onNodeWithText("Language").assertExists()
        rule.onNodeWithText("English").assertIsSelected()
        rule.onNodeWithText(AppLanguage.nameOf("sl")).assertIsNotSelected().performScrollTo().performClick()
        rule.onNodeWithText(text("en", R.string.carlink_setup_skip_home)).assertDoesNotExist()
        rule.onNodeWithText("Continue").performScrollTo().performClick()
        assertEquals(listOf("sl"), picked)
        assertEquals(1, continued)
    }

    @Test fun theScreenIsWrittenInTheLanguageThatIsLit() {
        show("sl")
        rule.onNodeWithText(AppLanguage.nameOf("sl")).assertIsSelected()
        rule.onNodeWithText(text("sl", R.string.carlink_settings_language)).assertExists()
        rule.onNodeWithText(text("sl", R.string.carlink_setup_continue)).assertExists()
        rule.onNodeWithText("Continue").assertDoesNotExist()
    }
}
