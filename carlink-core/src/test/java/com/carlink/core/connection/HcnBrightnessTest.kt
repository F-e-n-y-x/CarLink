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
import org.junit.Before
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

    @Before fun start() = HcnBrightness.resetForTest()

    @After fun reset() {
        HostIntegration.carSignalKey = "car_mode"
        HostIntegration.carSignalNight = null
        HcnBrightness.resetForTest()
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

    @Test fun equalLevelsAreReported() {
        hcnFirmware()
        levels(day = 10, night = 10, now = 10)
        assertFalse("no signal from equal levels", HcnBrightness.eligible(app))
        assertEquals(10, HcnBrightness.equalLevel(app))
        levels(day = 10, night = 9, now = 10)
        assertNull("levels apart: nothing to report", HcnBrightness.equalLevel(app))
    }

    @Test fun equalLevelsOnAnotherStereoAreNotReported() {
        levels(day = 10, night = 10, now = 10)
        assertNull("no HCN firmware", HcnBrightness.equalLevel(app))
    }

    @Test fun anHcnUnitWithoutBothLevelsIsLeftAlone() {
        hcnFirmware()
        Settings.System.putInt(app.contentResolver, HcnBrightness.KEY, 10)
        assertFalse(HcnBrightness.eligible(app))
        levels(day = 128, night = 128, now = 128)
        assertFalse("equal levels say nothing", HcnBrightness.eligible(app))
    }

    /** Each step is one change of screen_brightness, read the way the brightness observer reads it. */
    private fun brightness(vararg steps: Int): Boolean? {
        var last: Boolean? = null
        for (level in steps) {
            Settings.System.putInt(app.contentResolver, HcnBrightness.KEY, level)
            last = HeadUnitSignals.lightsNight(app)
        }
        return last
    }

    @Test fun aSignalOnlyOnceTheLightsHaveSwitchedTheScreenToNight() {
        hcnFirmware()
        levels(day = 255, night = 10, now = 255)
        assertTrue(HcnBrightness.eligible(app))
        assertNull("a unit whose lights never switched keeps sunrise/sunset", brightness(255))
        assertNull("a level moved by hand does not count as the lights", brightness(40))
        assertFalse(HcnBrightness.nightSeen(app))

        assertEquals("the firmware's own switch: day level straight to night level", true, brightness(255, 10))
        assertTrue(HcnBrightness.nightSeen(app))
        assertEquals("from then on, day too", false, brightness(255))

        HcnBrightness.install(app)
        assertEquals(HcnBrightness.KEY, HostIntegration.carSignalKey)
        brightness(10)
        assertEquals("Android Auto asks the same reading", true, HostIntegration.carSignalNight!!(app))
    }

    @Test fun theSliderDraggedToTheNightLevelDoesNotMarkTheUnit() {
        hcnFirmware()
        levels(day = 255, night = 10, now = 255)
        assertNull("255, 120, 10: a drag passes through the levels between", brightness(255, 120, 10))
        assertFalse(HcnBrightness.nightSeen(app))
        assertNull("starting already at the night level proves nothing", brightness(10, 10))
        assertFalse(HcnBrightness.nightSeen(app))
        assertEquals("255 straight to 10 does", true, brightness(120, 255, 10))
        assertTrue(HcnBrightness.nightSeen(app))
    }

    @Test fun aCoagentUnitWithTheHcnKeysKeepsItsOwnSignal() {
        hcnFirmware()
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "com.chinatsp.ifly" })
        levels(day = 255, night = 10, now = 255)
        Settings.System.putInt(app.contentResolver, "show_mode", 0)
        assertFalse(HcnBrightness.eligible(app))
        assertEquals("show_mode 0 is night", true, brightness(255, 10))
        assertFalse("the HCN check never ran", HcnBrightness.nightSeen(app))
        brightness(255)
        assertEquals("still show_mode, not the brightness", true, HeadUnitSignals.lightsNight(app))
    }

    @Test fun aScreenIllUnitKeepsItsOwnSignal() {
        hcnFirmware()
        levels(day = 255, night = 10, now = 255)
        Settings.System.putInt(app.contentResolver, ScreenIll.KEY, 1)
        assertFalse(HcnBrightness.eligible(app))
        assertEquals(true, HeadUnitSignals.lightsNight(app))
    }
}
