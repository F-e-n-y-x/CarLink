package com.carlink.app.ui

import android.content.Intent
import com.carlink.core.connection.SessionState
import com.carlink.core.core.Engine

/**
 * The launcher icon, or a wheel button mapped to "open CarLink", while a phone is projecting goes
 * straight back to that projection; Home stays one tap away on the projection's CarLink button (#176,
 * as DiPlay's own launcher does with a CarPlay session in the background). Pure, so every case is
 * unit-tested.
 *
 * Only the driver opening the app counts: ACTION_MAIN with CATEGORY_LAUNCHER (what launchers,
 * their shortcuts and wheel-key apps send). CarLink's own ways to Home (HomeLauncher, the floating
 * switcher, the projections' home buttons) send an explicit intent without an action; the car
 * tile's Settings and DiPlay's pages carry a "page" extra; Recents and a recreated activity restore
 * what was on screen. None of those leave Home.
 */
object LaunchIntoProjection {
    /** What HomeActivity was started with; null when there is no intent. */
    data class Launch(val action: String?, val categories: Set<String>, val hasPage: Boolean, val fromHistory: Boolean)

    fun shouldOpenProjection(
        launch: Launch?,
        /** The activity is being recreated (savedInstanceState != null). */
        recreated: Boolean,
        session: SessionState,
        /** Engines whose projection activity is resumed right now (ProjectionVisibility). */
        projectionsInFront: Set<Engine>,
    ): Boolean {
        if (recreated || launch == null) return false
        if (launch.action != Intent.ACTION_MAIN || Intent.CATEGORY_LAUNCHER !in launch.categories) return false
        if (launch.hasPage || launch.fromHistory) return false
        val active = session as? SessionState.Active ?: return false
        if (active.phase != SessionState.Phase.Connected) return false
        return active.request.engine !in projectionsInFront
    }

    fun launchOf(intent: Intent?): Launch? = intent?.let {
        Launch(it.action, it.categories.orEmpty(), it.hasExtra("page"),
            it.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0)
    }
}
