package com.carlink.app.engine

import com.carlink.app.ui.home.HomeMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineToastFilterTest {
    @Test fun `an ordinary toast is dropped`() = assertFalse(EngineToastFilter.shows(forced = false, isWirelessDisconnectHint = false))

    @Test fun `a toast Home has its own words for becomes Home's message`() {
        val texts = { id: Int -> "text $id" }
        assertEquals(HomeMessage.PHONE_BLUETOOTH_AGAIN,
            EngineToastFilter.message(texts(com.andrerinas.openheadunit.R.string.native_aa_wake_stood_down), texts))
        assertEquals(HomeMessage.HOTSPOT_UNREADABLE,
            EngineToastFilter.message(texts(com.andrerinas.openheadunit.R.string.hotspot_config_unreadable_toast), texts))
        assertNull(EngineToastFilter.message("another toast", texts))
    }

    @Test fun `a forced toast is shown`() = assertTrue(EngineToastFilter.shows(forced = true, isWirelessDisconnectHint = false))

    @Test fun `the wireless Wi-Fi hint is never shown`() {
        assertFalse(EngineToastFilter.shows(forced = false, isWirelessDisconnectHint = true))
        assertFalse(EngineToastFilter.shows(forced = true, isWirelessDisconnectHint = true))
    }
}
