package com.carlink.app.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import com.carlink.core.connection.SessionState
import com.carlink.core.core.Engine

/**
 * The launcher icon, or a wheel button mapped to "open CarLink", while a phone is projecting goes
 * straight back to that projection; Home stays one tap away on the projection's CarLink button (#176,
 * as DiPlay's own launcher does with a CarPlay session in the background). Pure, so every case is
 * unit-tested.
 *
 * Only the driver opening the app counts:
 * - ACTION_MAIN, with or without CATEGORY_LAUNCHER (launchers and their shortcuts send LAUNCHER;
 *   wheel-key apps and `am start -a MAIN -n …` often do not, as FYT's "Mod Config App" for #176),
 *   except the car dock start (CATEGORY_CAR_DOCK), which is Android's;
 * - an intent without an action sent by another app (an explicit component, `am start -n …`).
 *
 * CarLink's own ways to Home (HomeLauncher and its notification, the floating switcher, the CarPlay
 * waiting view, both projections' home buttons and notifications) send an explicit intent without
 * an action from CarLink's own package (the `:aa` process has the same package name; a
 * PendingIntent's sender is its creator), so they stay on Home. An intent without an action whose
 * sender Android does not name stays on Home too. The car tile's Settings and DiPlay's pages carry a
 * "page" extra; Recents and a recreated activity restore what was on screen. None of those leave Home.
 */
object LaunchIntoProjection {
    /** What HomeActivity was started with; null when there is no intent. */
    data class Launch(
        val action: String?,
        val categories: Set<String>,
        val hasPage: Boolean,
        val fromHistory: Boolean,
        /** The package that started HomeActivity (Activity.getReferrer), null when Android does not say. */
        val referrer: String? = null,
        /** CarLink's own package name (debug and release differ). */
        val ownPackage: String? = null,
        /** For the log only: the intent named HomeActivity's component. */
        val explicit: Boolean = false,
        /** For the log only: the intent's flags. */
        val flags: Int = 0,
        /** For the log only: the extras' keys (never their values). */
        val extraKeys: List<String> = emptyList(),
    )

    /** Where a start of HomeActivity goes, and why (for carlink.log). */
    enum class Decision(val why: String) {
        PROJECTION("projection"),
        RECREATED("recreated"),
        NO_INTENT("no intent"),
        NOT_THE_DRIVER("not opened by the driver"),
        PAGE("page extra"),
        FROM_RECENTS("from Recents"),
        NOT_CONNECTED("not connected"),
        ALREADY_IN_FRONT("projection already in front"),
    }

    fun shouldOpenProjection(
        launch: Launch?,
        /** The activity is being recreated (savedInstanceState != null). */
        recreated: Boolean,
        session: SessionState,
        /** Engines whose projection activity is resumed right now (ProjectionVisibility). */
        projectionsInFront: Set<Engine>,
    ): Boolean = decide(launch, recreated, session, projectionsInFront) == Decision.PROJECTION

    fun decide(launch: Launch?, recreated: Boolean, session: SessionState, projectionsInFront: Set<Engine>): Decision {
        if (recreated) return Decision.RECREATED
        if (launch == null) return Decision.NO_INTENT
        if (!openedByDriver(launch)) return Decision.NOT_THE_DRIVER
        if (launch.hasPage) return Decision.PAGE
        if (launch.fromHistory) return Decision.FROM_RECENTS
        val active = session as? SessionState.Active ?: return Decision.NOT_CONNECTED
        if (active.phase != SessionState.Phase.Connected) return Decision.NOT_CONNECTED
        return if (active.request.engine in projectionsInFront) Decision.ALREADY_IN_FRONT else Decision.PROJECTION
    }

    private fun openedByDriver(launch: Launch): Boolean = when (launch.action) {
        Intent.ACTION_MAIN -> Intent.CATEGORY_CAR_DOCK !in launch.categories
        null -> launch.referrer != null && launch.ownPackage != null && launch.referrer != launch.ownPackage && launch.referrer != "android" // the system itself is not the driver
        else -> false
    }

    /** One carlink.log line per start, so a report shows what a launcher or wheel app sends (#176). */
    fun logLine(how: String, launch: Launch?, decision: Decision): String {
        val where = if (decision == Decision.PROJECTION) "projection" else "Home (${decision.why})"
        if (launch == null) return "HomeActivity started ($how): no intent -> $where"
        val from = when (launch.referrer) {
            null -> "unknown"
            launch.ownPackage -> "CarLink"
            else -> launch.referrer
        }
        return "HomeActivity started ($how): action=${short(launch.action) ?: "none"} " +
            "categories=[${launch.categories.sorted().joinToString(",") { short(it)!! }}] " +
            "explicit=${if (launch.explicit) "yes" else "no"} flags=[${flagNames(launch.flags).joinToString(",")}] " +
            "extras=[${launch.extraKeys.joinToString(",")}] from=$from -> $where"
    }

    private fun short(name: String?): String? =
        name?.removePrefix("android.intent.action.")?.removePrefix("android.intent.category.")

    private val FLAGS = listOf(
        Intent.FLAG_ACTIVITY_NEW_TASK to "NEW_TASK",
        Intent.FLAG_ACTIVITY_CLEAR_TASK to "CLEAR_TASK",
        Intent.FLAG_ACTIVITY_CLEAR_TOP to "CLEAR_TOP",
        Intent.FLAG_ACTIVITY_SINGLE_TOP to "SINGLE_TOP",
        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT to "REORDER_TO_FRONT",
        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED to "RESET_TASK_IF_NEEDED",
        Intent.FLAG_ACTIVITY_BROUGHT_TO_FRONT to "BROUGHT_TO_FRONT",
        Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY to "FROM_HISTORY",
        Intent.FLAG_ACTIVITY_MULTIPLE_TASK to "MULTIPLE_TASK",
        Intent.FLAG_ACTIVITY_NO_HISTORY to "NO_HISTORY",
    )

    private fun flagNames(flags: Int) = FLAGS.filter { (bit, _) -> flags and bit != 0 }.map { it.second }

    /**
     * What [activity] was started with. Call it before anything removes extras. [intent] is the new
     * intent in onNewIntent, where Android has already set the activity's referrer to its sender;
     * a referrer extra on [intent] itself wins, as in Activity.getReferrer.
     */
    fun launchOf(activity: Activity, intent: Intent?): Launch? = intent?.let {
        Launch(
            action = it.action,
            categories = it.categories.orEmpty(),
            hasPage = it.hasExtra("page"),
            fromHistory = it.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0,
            referrer = referrerOf(activity, it),
            ownPackage = activity.packageName,
            explicit = it.component != null,
            flags = it.flags,
            extraKeys = runCatching { it.extras?.keySet()?.sorted() }.getOrNull().orEmpty(),
        )
    }

    private fun referrerOf(activity: Activity, intent: Intent): String? = runCatching {
        @Suppress("DEPRECATION")
        val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_REFERRER)
            ?: intent.getStringExtra(Intent.EXTRA_REFERRER_NAME)?.let(Uri::parse)
            ?: activity.referrer
        uri?.takeIf { it.scheme == "android-app" }?.host
    }.getOrNull()
}
