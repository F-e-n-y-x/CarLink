package com.carlink.app.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineToastFilterTest {
    @Test fun `an ordinary toast is dropped`() = assertFalse(EngineToastFilter.shows(forced = false, isWirelessDisconnectHint = false))

    @Test fun `a forced toast is shown`() = assertTrue(EngineToastFilter.shows(forced = true, isWirelessDisconnectHint = false))

    @Test fun `the wireless Wi-Fi hint is never shown`() {
        assertFalse(EngineToastFilter.shows(forced = false, isWirelessDisconnectHint = true))
        assertFalse(EngineToastFilter.shows(forced = true, isWirelessDisconnectHint = true))
    }
}
