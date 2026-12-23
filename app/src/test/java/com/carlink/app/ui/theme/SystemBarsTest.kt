package com.carlink.app.ui.theme

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.WindowCompat
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The status and navigation bar icons are readable on CarLink's theme, whatever Android's own mode is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "w1024dp-h600dp-land-notnight-mdpi", application = Application::class)
class SystemBarsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun lightBars() = rule.runOnIdle {
        WindowCompat.getInsetsController(rule.activity.window, rule.activity.window.decorView)
            .let { it.isAppearanceLightStatusBars to it.isAppearanceLightNavigationBars }
    }

    @Test fun theIconsFollowCarLinksThemeNotAndroids() {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        rule.setContent { CarLinkTheme(UiProfile.CAR, mode) { rule.activity.SystemBarsFollowTheme() } }
        assertEquals("dark icons on light", true to true, lightBars())
        mode = ThemeMode.DARK
        assertEquals("light icons on dark, though Android is in day mode", false to false, lightBars())
    }
}
