package com.carlink.app.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home asks for "Display over other apps" when the floating button is on but cannot show. */
class OverlayAskTest {
    private fun show(
        floatingSwitcher: Boolean = true,
        overlayGranted: Boolean = false,
        projectionConnected: Boolean = true,
        dismissed: Boolean = false,
    ) = OverlayAsk.shouldShow(floatingSwitcher, overlayGranted, projectionConnected, dismissed)

    @Test fun asksWhenTheButtonIsOnButCannotShow() = assertTrue(show())

    @Test fun grantedHidesIt() = assertFalse(show(overlayGranted = true))

    @Test fun floatingSwitcherOffHidesIt() = assertFalse(show(floatingSwitcher = false))

    @Test fun notBeforeTheFirstConnection() = assertFalse(show(projectionConnected = false))

    @Test fun notNowIsRemembered() = assertFalse(show(dismissed = true))

    // #97: the ask names the permission; the Finish setup card below it counts only the rest.
    @Test fun finishCardDoesNotCountWhatTheAskNames() {
        assertEquals(0, OverlayAsk.finishCount(1, overlayDeferred = true, asking = true))
        assertEquals(2, OverlayAsk.finishCount(3, overlayDeferred = true, asking = true))
        assertEquals(3, OverlayAsk.finishCount(3, overlayDeferred = true, asking = false))
        assertEquals(2, OverlayAsk.finishCount(2, overlayDeferred = false, asking = true))
    }

    @Test fun onlyOnIdleAndConnectedHome() {
        assertTrue(OverlayAsk.showsIn(HomeMode.READY_PHONE))
        assertTrue(OverlayAsk.showsIn(HomeMode.READY_EMPTY))
        assertTrue(OverlayAsk.showsIn(HomeMode.CONNECTED))
        assertFalse(OverlayAsk.showsIn(HomeMode.PERMISSION))
        assertFalse(OverlayAsk.showsIn(HomeMode.CONNECTING))
        assertFalse(OverlayAsk.showsIn(HomeMode.NOT_ANSWERING))
        assertFalse(OverlayAsk.showsIn(HomeMode.FAILED))
    }
}
