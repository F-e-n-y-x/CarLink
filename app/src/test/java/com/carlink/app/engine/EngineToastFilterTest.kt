package com.carlink.app.engine

import android.app.Application
import com.carlink.app.ui.home.HomeMessage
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
@Config(sdk = [35], application = Application::class)
class EngineToastFilterTest {
    @Test fun `an ordinary toast is dropped`() = assertFalse(EngineToastFilter.shows(forced = false, isWirelessDisconnectHint = false))

    @Test fun `a toast Home has its own words for becomes Home's message`() {
        // The engine's own texts, as the engine shows them.
        val app = RuntimeEnvironment.getApplication()
        assertEquals(HomeMessage.PHONE_BLUETOOTH_AGAIN,
            EngineToastFilter.message(app.getString(com.andrerinas.openheadunit.R.string.native_aa_wake_stood_down), app::getString))
        assertEquals(HomeMessage.HOTSPOT_UNREADABLE,
            EngineToastFilter.message(app.getString(com.andrerinas.openheadunit.R.string.hotspot_config_unreadable_toast), app::getString))
        assertNull(EngineToastFilter.message(app.getString(com.andrerinas.openheadunit.R.string.wifi_disconnect_toast), app::getString))
    }

    @Test fun `a forced toast is shown`() = assertTrue(EngineToastFilter.shows(forced = true, isWirelessDisconnectHint = false))

    @Test fun `the wireless Wi-Fi hint is never shown`() {
        assertFalse(EngineToastFilter.shows(forced = false, isWirelessDisconnectHint = true))
        assertFalse(EngineToastFilter.shows(forced = true, isWirelessDisconnectHint = true))
    }
}
