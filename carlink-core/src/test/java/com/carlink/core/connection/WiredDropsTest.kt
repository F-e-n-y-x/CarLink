package com.carlink.core.connection

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class WiredDropsTest {
    @Before @After fun clear() = WiredDrops.clear()

    @Test fun oneDropMayBeThePulledCableTwoAreNot() {
        WiredDrops.note(1_000)
        assertFalse(WiredDrops.repeated(2_000))
        WiredDrops.note(124_000) // #97: sessions of about two minutes
        assertTrue(WiredDrops.repeated(125_000))
    }

    @Test fun aNewChargingSettingForgetsThemAndTellsTheScreens() {
        repeat(2) { WiredDrops.note(1_000) }
        val before = WiredDrops.changes.value
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val charging = com.carlink.core.settings.AdvancedSettings.all.single { it.id == "cp_usb_charging" }
        (charging.control as com.carlink.core.settings.Control.Choice).write(com.carlink.core.settings.EngineAccess(app), "low")
        assertFalse(WiredDrops.repeated(2_000))
        org.junit.Assert.assertNotEquals("Home maps the running session again", before, WiredDrops.changes.value)
    }

    @Test fun oldDropsAreForgotten() {
        WiredDrops.note(0)
        WiredDrops.note(WiredDrops.WINDOW_MILLIS + 1)
        assertFalse(WiredDrops.repeated(WiredDrops.WINDOW_MILLIS + 2))
        WiredDrops.note(WiredDrops.WINDOW_MILLIS + 3)
        assertTrue(WiredDrops.repeated(WiredDrops.WINDOW_MILLIS + 4))
        assertFalse(WiredDrops.repeated(3 * WiredDrops.WINDOW_MILLIS))
    }
}
