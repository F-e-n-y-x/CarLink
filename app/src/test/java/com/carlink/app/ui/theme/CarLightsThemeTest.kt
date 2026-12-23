package com.carlink.app.ui.theme

import android.app.Application
import android.os.Looper
import android.provider.Settings
import androidx.compose.ui.test.junit4.createComposeRule
import com.carlink.core.connection.HeadUnitSignals
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** #125: under "Follow car", CarLink's own screens follow the stereo's headlight signal. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1024dp-h600dp-land-notnight-mdpi", application = Application::class)
class CarLightsThemeTest {
    @get:Rule val rule = createComposeRule()
    private val app: Application get() = RuntimeEnvironment.getApplication()

    private fun lights(value: String?) {
        Settings.System.putString(app.contentResolver, KEY, value)
        app.contentResolver.notifyChange(Settings.System.getUriFor(KEY), null)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After fun noSignal() = lights(null)

    private fun shows(mode: ThemeMode): () -> Boolean {
        var dark = false
        rule.setContent { CarLinkTheme(UiProfile.CAR, mode) { dark = LocalCarLinkColors.current === CarLinkDark.ext } }
        return { rule.waitForIdle(); dark }
    }

    @Test fun theLightsTurnCarLinksScreensDarkAndLightAgain() {
        lights("0")
        HeadUnitSignals.install(app)
        rule.mainClock.autoAdvance = false
        val dark = shows(ThemeMode.FOLLOW_SYSTEM)
        assertEquals(false, dark())
        lights("1")
        rule.mainClock.advanceTimeBy(500)
        assertEquals("a tunnel's flicker does not switch it", false, dark())
        rule.mainClock.advanceTimeBy(3_000)
        assertEquals(true, dark())
        lights("0")
        rule.mainClock.advanceTimeBy(3_000)
        assertEquals(false, dark())
    }

    @Test fun lightsAlreadyOnAreUsedFromTheFirstFrame() {
        lights("1")
        HeadUnitSignals.install(app)
        rule.mainClock.autoAdvance = false
        assertEquals(true, shows(ThemeMode.FOLLOW_SYSTEM)())
    }

    @Test fun aFixedThemeIgnoresTheLights() {
        lights("1")
        HeadUnitSignals.install(app)
        assertEquals(false, shows(ThemeMode.LIGHT)())
    }

    @Test fun withoutASignalAndroidsOwnModeDecides() {
        assertEquals(false, shows(ThemeMode.FOLLOW_SYSTEM)())
    }

    private companion object { const val KEY = "SETTING_SCREEN_ILL" }
}
