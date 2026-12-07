package com.carlink.core.connection

import android.app.Application
import android.content.pm.PackageInfo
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class HcnBrightnessTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @After fun reset() {
        HostIntegration.carSignalKey = "car_mode"
        HostIntegration.carSignalNight = null
    }

    private fun hcnFirmware() = shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "com.hcn.autosetting" })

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

    @Test fun anotherStereoWithTheSameKeysIsLeftAlone() {
        levels(day = 255, night = 10, now = 10)
        assertFalse("no HCN firmware", HcnBrightness.eligible(app))
        assertNull(HeadUnitSignals.lightsNight(app))
        HcnBrightness.install(app)
        assertNull(HostIntegration.carSignalNight)
        assertEquals("car_mode", HostIntegration.carSignalKey)
    }

    @Test fun anHcnUnitWithoutBothLevelsIsLeftAlone() {
        hcnFirmware()
        Settings.System.putInt(app.contentResolver, HcnBrightness.KEY, 10)
        assertFalse(HcnBrightness.eligible(app))
        levels(day = 128, night = 128, now = 128)
        assertFalse("equal levels say nothing", HcnBrightness.eligible(app))
    }

    @Test fun aSignalOnlyOnceTheNightLevelHasBeenSeen() {
        hcnFirmware()
        levels(day = 255, night = 10, now = 255)
        assertTrue(HcnBrightness.eligible(app))
        assertNull("a unit whose lights never switched keeps sunrise/sunset", HeadUnitSignals.lightsNight(app))
        levels(day = 255, night = 10, now = 40)
        assertNull("a level moved by hand does not count as the lights", HeadUnitSignals.lightsNight(app))
        assertFalse(HcnBrightness.nightSeen(app))

        levels(day = 255, night = 10, now = 10)
        assertEquals(true, HeadUnitSignals.lightsNight(app))
        assertTrue(HcnBrightness.nightSeen(app))
        levels(day = 255, night = 10, now = 255)
        assertEquals("from then on, day too", false, HeadUnitSignals.lightsNight(app))

        HcnBrightness.install(app)
        assertEquals(HcnBrightness.KEY, HostIntegration.carSignalKey)
        levels(day = 255, night = 10, now = 10)
        assertEquals("Android Auto asks the same reading", true, HostIntegration.carSignalNight!!(app))
    }

    @Test fun aScreenIllUnitKeepsItsOwnSignal() {
        hcnFirmware()
        levels(day = 255, night = 10, now = 255)
        Settings.System.putInt(app.contentResolver, ScreenIll.KEY, 1)
        assertFalse(HcnBrightness.eligible(app))
        assertEquals(true, HeadUnitSignals.lightsNight(app))
    }
}
