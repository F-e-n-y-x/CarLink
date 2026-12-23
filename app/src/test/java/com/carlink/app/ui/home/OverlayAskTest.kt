package com.carlink.app.ui.home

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
        finishCardShown: Boolean = false,
    ) = OverlayAsk.shouldShow(floatingSwitcher, overlayGranted, projectionConnected, dismissed, finishCardShown)

    @Test fun asksWhenTheButtonIsOnButCannotShow() = assertTrue(show())

    @Test fun grantedHidesIt() = assertFalse(show(overlayGranted = true))

    @Test fun floatingSwitcherOffHidesIt() = assertFalse(show(floatingSwitcher = false))

    @Test fun notBeforeTheFirstConnection() = assertFalse(show(projectionConnected = false))

    @Test fun notNowIsRemembered() = assertFalse(show(dismissed = true))

    // The Finish setup card already lists the permission; one card at a time.
    @Test fun finishCardTakesPrecedence() = assertFalse(show(finishCardShown = true))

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
