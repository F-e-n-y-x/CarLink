package com.carlink.core.connection

import android.app.Application
import android.provider.Settings
import com.andrerinas.openheadunit.HostIntegration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class HcnBrightnessTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @After fun reset() {
        HostIntegration.carSignalKey = "car_mode"
        HostIntegration.carSignalNight = null
    }

    private fun levels(day: Int, night: Int, now: Int) {
        Settings.System.putInt(app.contentResolver, HcnBrightness.DAY_KEY, day)
        Settings.System.putInt(app.contentResolver, HcnBrightness.NIGHT_KEY, night)
        Settings.System.putInt(app.contentResolver, HcnBrightness.KEY, now)
    }

    @Test fun theScreenLevelGivesTheLights() {
        assertEquals(true, HcnBrightness.nightFrom(10, 255, 10))
        assertEquals(false, HcnBrightness.nightFrom(255, 255, 10))
        assertEquals("a level moved by hand counts as the nearer one", true, HcnBrightness.nightFrom(60, 255, 10))
        assertEquals(false, HcnBrightness.nightFrom(200, 255, 10))
        assertNull("no signal when both levels are the same", HcnBrightness.nightFrom(10, 10, 10))
        assertNull(HcnBrightness.nightFrom(null, 255, 10))
    }

    @Test fun onlyAUnitWithBothLevelsFollowsThem() {
        Settings.System.putInt(app.contentResolver, HcnBrightness.KEY, 10)
        assertFalse("screen_brightness alone is any phone", HcnBrightness.present(app))
        HcnBrightness.install(app)
        assertNull(HostIntegration.carSignalNight)

        levels(day = 255, night = 10, now = 10)
        assertTrue(HcnBrightness.present(app))
        assertEquals(true, HeadUnitSignals.lightsNight(app))
        levels(day = 255, night = 10, now = 255)
        assertEquals(false, HeadUnitSignals.lightsNight(app))

        HcnBrightness.install(app)
        assertEquals(HcnBrightness.KEY, HostIntegration.carSignalKey)
        levels(day = 255, night = 10, now = 10)
        assertEquals("Android Auto asks the same reading", true, HostIntegration.carSignalNight!!(app))
    }

    @Test fun aScreenIllUnitKeepsItsOwnSignal() {
        levels(day = 255, night = 10, now = 255)
        Settings.System.putInt(app.contentResolver, ScreenIll.KEY, 1)
        assertFalse(HcnBrightness.present(app))
        assertEquals(true, HeadUnitSignals.lightsNight(app))
    }
}
