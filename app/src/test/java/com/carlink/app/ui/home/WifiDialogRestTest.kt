package com.carlink.app.ui.home

import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.carlink.app.ui.theme.CarLinkTheme
import com.carlink.app.ui.theme.ThemeMode
import com.carlink.app.ui.theme.UiProfile
import com.carlink.app.ui.windowRoots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The Wi-Fi dialog comes to rest on every stereo: no frames of its own, and one for each that is asked for.
 * Without the compose rule, whose waitForIdle keeps asking for layouts here (see measureDialogsOnce).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class WifiDialogRestTest {
    private val looper get() = shadowOf(Looper.getMainLooper())

    /** Runs the main thread for [millis], and fails if it is never done. */
    private fun pass(millis: Long) {
        val end = SystemClock.uptimeMillis() + millis
        var tasks = 0
        while (looper.nextScheduledTaskTime.let { it != Duration.ZERO && it.toMillis() <= end }) {
            assertTrue("never at rest", tasks++ < 2_000)
            looper.runOneTask()
        }
        looper.idleFor(Duration.ofMillis(maxOf(0, end - SystemClock.uptimeMillis())))
    }

    private fun check(size: String, touch: Boolean, focus: Boolean) {
        RuntimeEnvironment.setQualifiers(size)
        InstrumentationRegistry.getInstrumentation().setInTouchMode(touch)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    CarLinkTheme(UiProfile.CAR, ThemeMode.DARK, liteRendering = true) { WifiPasswordDialog(false, "Home Wi-Fi", { _, _ -> }, {}) }
                }
            }
            pass(1_000)
            val dialog: View = windowRoots().last()
            if (focus) { dialog.requestFocus(); pass(1_000) }
            var frames = 0
            dialog.viewTreeObserver.addOnPreDrawListener { frames++; true }
            val case = "$size touch=$touch focus=$focus"
            pass(3_000)
            assertEquals("$case: frames at rest", 0, frames)
            repeat(5) { dialog.requestLayout(); dialog.invalidate(); pass(500) }
            assertEquals("$case: frames for five layouts", 5, frames)
        }
    }

    @Test fun theDialogRestsOnEveryScreen() {
        for (size in listOf("w800dp-h480dp-land-mdpi", "w1024dp-h600dp-land-mdpi", "w800dp-h240dp-land-mdpi"))
            for (touch in listOf(true, false)) for (focus in listOf(false, true)) check(size, touch, focus)
    }
}
