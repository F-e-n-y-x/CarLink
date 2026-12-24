package com.carlink.app.ui.home

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.test.platform.app.InstrumentationRegistry
import com.carlink.app.R
import com.carlink.app.ui.measureDialogsOnce
import com.carlink.app.ui.theme.CarLinkTheme
import com.carlink.app.ui.theme.ThemeMode
import com.carlink.app.ui.theme.UiProfile
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Wi-Fi dialog on a 7-inch stereo with a knob: only its text fields are typing, not its buttons. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w800dp-h480dp-land-mdpi")
class WifiDialogFocusTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun text(id: Int) = compose.activity.getString(id)
    private fun words() = compose.onNodeWithText(text(R.string.carlink_home_wifi_dialog_body))
    private fun field(label: Int) = compose.onNode(hasSetTextAction() and hasText(text(label)))

    @Before fun open() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        // Not compose.setContent: it waits for idle before the dialog can be widened.
        compose.runOnUiThread {
            compose.activity.setContent {
                CarLinkTheme(UiProfile.CAR, ThemeMode.DARK, liteRendering = true) { WifiPasswordDialog(false, "Home Wi-Fi", { _, _ -> }, {}) }
            }
        }
        compose.measureDialogsOnce()
    }

    @Test fun aTextFieldHidesTheWordsAndTheButtonsBringThemBack() {
        field(R.string.carlink_home_same_wifi_password).requestFocus().assertIsFocused()
        words().assertDoesNotExist()
        listOf(R.string.carlink_home_wifi_change_name, R.string.carlink_settings_wifi_show).forEach {
            field(R.string.carlink_home_same_wifi_password).requestFocus()
            compose.onNodeWithText(text(it)).requestFocus().assertIsFocused()
            words().assertExists()
        }
    }

    @Test fun theNameIsTypingToo() {
        compose.onNodeWithText(text(R.string.carlink_home_wifi_change_name)).performClick()
        field(R.string.carlink_settings_wifi_name).requestFocus().assertIsFocused()
        words().assertDoesNotExist()
        field(R.string.carlink_home_same_wifi_password).requestFocus().assertIsFocused()
        words().assertDoesNotExist()
    }
}
