package com.carlink.app.ui.home

/**
 * Home's ask for "Display over other apps" after the setup. Without it the floating button never
 * shows over CarPlay or Android Auto, and the setup asks only once (on the first picture), where it
 * is easy to skip. Pure, for tests.
 */
internal object OverlayAsk {
    /**
     * The floating button is on but cannot show, a phone has had its picture at least once (so the
     * driver has seen what the button is for), and the driver has not said "Not now". The "Finish
     * setup" card lists the permission already, so it waits while that card shows.
     */
    fun shouldShow(floatingSwitcher: Boolean, overlayGranted: Boolean, projectionConnected: Boolean,
                   dismissed: Boolean, finishCardShown: Boolean): Boolean =
        floatingSwitcher && !overlayGranted && projectionConnected && !dismissed && !finishCardShown

    /** Not while connecting or on a failure, where Home has one thing to say. */
    fun showsIn(mode: HomeMode): Boolean = mode.isIdle() || mode == HomeMode.CONNECTED
}
