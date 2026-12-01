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
class ScreenIllTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @After fun reset() { HostIntegration.carSignalKey = "car_mode" }

    @Test fun valueMapsToNightOrDay() {
        assertEquals(true, ScreenIll.nightFromValue("1"))
        assertEquals(false, ScreenIll.nightFromValue(" 0"))
        assertNull(ScreenIll.nightFromValue(null))
        assertNull(ScreenIll.nightFromValue("on"))
    }

    @Test fun onlyAUnitWithTheKeyFollowsIt() {
        assertFalse(ScreenIll.present(app))
        assertNull(ScreenIll.lightsNight(app))
        ScreenIll.install(app)
        assertEquals("car_mode", HostIntegration.carSignalKey)

        Settings.System.putInt(app.contentResolver, ScreenIll.KEY, 1)
        assertTrue(ScreenIll.present(app))
        assertEquals(true, HeadUnitSignals.lightsNight(app))
        Settings.System.putInt(app.contentResolver, ScreenIll.KEY, 0)
        assertEquals(false, HeadUnitSignals.lightsNight(app))
        ScreenIll.install(app)
        assertEquals(ScreenIll.KEY, HostIntegration.carSignalKey)
    }
}
