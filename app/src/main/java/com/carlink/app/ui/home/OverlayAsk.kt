package com.carlink.app.ui.home

/**
 * Home's ask for "Display over other apps" after the setup. Without it the floating button never
 * shows over CarPlay or Android Auto, and the setup asks only once (on the first picture), where it
 * is easy to skip. Pure, for tests.
 */
internal object OverlayAsk {
    /**
     * The floating button is on but cannot show, a phone has had its picture at least once (so the
     * driver has seen what the button is for), and the driver has not said "Not now". It names what is
     * missing, so it comes before the "Finish setup" card, which only counts (#97).
     */
    fun shouldShow(floatingSwitcher: Boolean, overlayGranted: Boolean, projectionConnected: Boolean,
                   dismissed: Boolean): Boolean =
        floatingSwitcher && !overlayGranted && projectionConnected && !dismissed

    /** What the "Finish setup" card still counts: not the permission this card asks for right above it. */
    fun finishCount(deferred: Int, overlayDeferred: Boolean, asking: Boolean): Int =
        if (asking && overlayDeferred) deferred - 1 else deferred

    /** Not while connecting or on a failure, where Home has one thing to say. */
    fun showsIn(mode: HomeMode): Boolean = mode.isIdle() || mode == HomeMode.CONNECTED
}
