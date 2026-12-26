package com.carlink.core.detect

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.provider.Settings
import android.view.Display
import android.view.Surface
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.shadows.ShadowSensor

/** What counts as a phone or tablet whose screen turns, so CarPlay gets the square canvas (#33, #65). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class HeadUnitDetectorTest {
    private val app get() = RuntimeEnvironment.getApplication()

    /** Everything a turning tablet has: a real accelerometer, auto-rotate on, a phone radio. */
    @Before fun tabletParts() {
        shadowOf(app.getSystemService(Context.SENSOR_SERVICE) as SensorManager).addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY, true)
        autoRotate(true)
    }

    @After fun reset() { ScreenType.forcedHandheld = null }

    /** The screen is wide the way it is built in; by itself Robolectric shows a wide screen as a phone held sideways. */
    private fun builtInWide() = ShadowDisplayManager.setNaturallyPortrait(Display.DEFAULT_DISPLAY, false)

    private fun autoRotate(on: Boolean) = Settings.System.putInt(app.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (on) 1 else 0)

    @Test @Config(qualifiers = "w1280dp-h800dp-land") fun aTabletTurns() {
        builtInWide()
        assertEquals(true, HeadUnitDetector.handheld(app))
    }

    @Test @Config(qualifiers = "w411dp-h914dp-port") fun aPhoneTurns() = assertEquals(true, HeadUnitDetector.handheld(app))

    @Test @Config(qualifiers = "w914dp-h411dp-land") fun aPhoneHeldSidewaysStillTurns() = assertEquals(true, HeadUnitDetector.handheld(app))

    @Test @Config(qualifiers = "w1280dp-h480dp-land-hdpi") fun aDashboardScreenDoesNotTurn() {
        builtInWide()
        assertEquals(false, HeadUnitDetector.handheld(app))
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land") fun aScreenWithAutoRotateOffDoesNotTurn() {
        builtInWide()
        autoRotate(false)
        assertEquals(false, HeadUnitDetector.handheld(app))
    }

    @Test @Config(qualifiers = "w1280dp-h480dp-land-hdpi") fun theDriversScreenTypeWins() {
        builtInWide()
        ScreenType.forcedHandheld = true
        assertEquals(true, HeadUnitDetector.handheld(app))
    }

    @Test fun onlyScreensBuiltInWideAreDashboardScreens() {
        fun dash(width: Int, height: Int, rotation: Int = Surface.ROTATION_0) = HeadUnitDetector.isDashShape(width, height, rotation)
        for ((w, h) in listOf(1920 to 720, 1280 to 480, 1600 to 720, 2560 to 720)) assertEquals("$w x $h", true, dash(w, h))
        // Tablets, and stereos no wider than one, stay with the other signs.
        for ((w, h) in listOf(2560 to 1600, 1280 to 720, 1024 to 600, 2000 to 1200)) assertEquals("$w x $h", false, dash(w, h))
        assertEquals("a phone upright", false, dash(1080, 2400))
        assertEquals("a phone held sideways", false, dash(2400, 1080, Surface.ROTATION_90))
        assertEquals("the other way round", false, dash(2400, 1080, Surface.ROTATION_270))
        assertEquals("a dashboard screen turned by an app", true, dash(720, 1920, Surface.ROTATION_90))
        assertEquals("no size yet", false, dash(0, 0))
    }
}
