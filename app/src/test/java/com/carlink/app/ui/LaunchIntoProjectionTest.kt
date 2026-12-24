package com.carlink.app.ui

import com.carlink.core.connection.FailureReason
import com.carlink.core.connection.ProgressStage
import com.carlink.core.connection.SessionRequest
import com.carlink.core.connection.SessionState
import com.carlink.core.connection.SessionState.Phase
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.settings.WirelessPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #176: the launcher icon (or a wheel button mapped to "open CarLink") during a session goes back to the projection. */
class LaunchIntoProjectionTest {
    private val carPlay = SessionRequest(Engine.CARPLAY, Transport.WIRELESS, "AA:BB:CC:00:00:01", "Sara’s iPhone")
    private val androidAuto = SessionRequest(Engine.ANDROID_AUTO, Transport.USB, null, "Pixel 8")
    private fun connected(request: SessionRequest) = SessionState.Active(request, WirelessPath.WIFI_DIRECT, 1, Phase.Connected)

    private val launcher = LaunchIntoProjection.Launch(
        action = "android.intent.action.MAIN",
        categories = setOf("android.intent.category.LAUNCHER"),
        hasPage = false,
        fromHistory = false,
        referrer = "com.android.launcher3",
        ownPackage = OWN,
    )

    /** CarLink's own ways to Home: an explicit intent without an action, started from CarLink's package. */
    private val internal = LaunchIntoProjection.Launch(
        action = null,
        categories = emptySet(),
        hasPage = false,
        fromHistory = false,
        referrer = OWN,
        ownPackage = OWN,
        explicit = true,
    )

    private fun opens(
        session: SessionState,
        launch: LaunchIntoProjection.Launch? = launcher,
        recreated: Boolean = false,
        inFront: Set<Engine> = emptySet(),
    ) = LaunchIntoProjection.shouldOpenProjection(launch, recreated, session, inFront)

    @Test
    fun launcherDuringAConnectedSessionOpensItsProjection() {
        assertTrue(opens(connected(carPlay)))
        assertTrue(opens(connected(androidAuto)))
        // Another engine's stale "in front" report does not count as this session's picture.
        assertTrue(opens(connected(carPlay), inFront = setOf(Engine.ANDROID_AUTO)))
    }

    @Test
    fun launcherWithoutALiveSessionShowsHome() {
        assertFalse(opens(SessionState.Idle))
        listOf(Phase.Starting, Phase.Progress(2, 4, ProgressStage.HANDSHAKE), Phase.Retrying(2, FailureReason.LINK_TOO_WEAK))
            .forEach { assertFalse(it.toString(), opens(SessionState.Active(carPlay, WirelessPath.WIFI_DIRECT, 1, it))) }
        assertFalse(opens(SessionState.Failed(carPlay, null, FailureReason.ENGINE, null)))
        assertFalse(opens(SessionState.Blocked(carPlay, emptyList())))
    }

    @Test
    fun projectionAlreadyInFrontShowsHome() {
        assertFalse(opens(connected(carPlay), inFront = setOf(Engine.CARPLAY)))
        assertFalse(opens(connected(androidAuto), inFront = setOf(Engine.ANDROID_AUTO)))
    }

    @Test
    fun internalNavigationsShowHome() {
        // HomeLauncher.openHome, the switcher, the projections' home buttons: an explicit intent without an action.
        assertFalse(opens(connected(carPlay), launcher.copy(action = null, categories = emptySet(), referrer = OWN)))
        // The car tile's "Settings over a running projection" and DiPlay's pages carry a page extra.
        assertFalse(opens(connected(carPlay), launcher.copy(hasPage = true)))
        // MAIN without LAUNCHER (the car dock filter) is not the driver opening CarLink.
        assertFalse(opens(connected(carPlay), launcher.copy(categories = setOf("android.intent.category.CAR_DOCK"))))
        // Recents restores what was on screen.
        assertFalse(opens(connected(carPlay), launcher.copy(fromHistory = true)))
        assertFalse(opens(connected(carPlay), launch = null))
    }

    @Test
    fun recreationShowsHome() {
        assertFalse(opens(connected(carPlay), recreated = true))
    }

    @Test
    fun mainWithoutLauncherCategoryFromAWheelAppOpensItsProjection() {
        // #176 follow-up: wipika's FYT "Mod Config App" (com.syu.ms) opens CarLink without going to CarPlay.
        // `am start -a MAIN -n …` or a hand-built Intent(ACTION_MAIN).setComponent(…): no LAUNCHER category.
        val wheel = launcher.copy(categories = emptySet(), referrer = "com.syu.ms", explicit = true)
        assertTrue(opens(connected(carPlay), wheel))
        assertTrue(opens(connected(androidAuto), wheel.copy(categories = setOf("android.intent.category.DEFAULT"))))
        // Even when Android does not say who sent it: ACTION_MAIN is never one of CarLink's own ways to Home.
        assertTrue(opens(connected(carPlay), wheel.copy(referrer = null)))
    }

    @Test
    fun explicitIntentWithoutActionFromAnotherAppOpensItsProjection() {
        // getPackageManager-free wheel apps and `am start -n`: an explicit component, no action, sent by another package.
        assertTrue(opens(connected(carPlay), internal.copy(referrer = "com.syu.ms")))
        assertTrue(opens(connected(androidAuto), internal.copy(referrer = "com.android.shell")))
    }

    @Test
    fun widenedRuleKeepsTheExclusions() {
        val wheelMain = launcher.copy(categories = emptySet(), referrer = "com.syu.ms")
        val wheelExplicit = internal.copy(referrer = "com.syu.ms")
        listOf(wheelMain, wheelExplicit).forEach { launch ->
            assertFalse(opens(connected(carPlay), launch.copy(hasPage = true)))
            assertFalse(opens(connected(carPlay), launch.copy(fromHistory = true)))
            assertFalse(opens(connected(carPlay), launch, recreated = true))
            assertFalse(opens(SessionState.Idle, launch))
            assertFalse(opens(connected(carPlay), launch, inFront = setOf(Engine.CARPLAY)))
        }
        // The car dock start is Android's, not the driver's.
        assertFalse(opens(connected(carPlay), wheelMain.copy(categories = setOf("android.intent.category.CAR_DOCK"))))
    }

    @Test
    fun everyInternalWayToHomeStaysOnHome() {
        val newTask = 0x10000000; val clearTop = 0x04000000; val singleTop = 0x20000000; val reorder = 0x00020000
        val paths = mapOf(
            // entry/HomeLauncher.openHome (USB unplug, boot, Bluetooth phone, AA engine start), direct start.
            "HomeLauncher" to internal.copy(flags = newTask or singleTop or clearTop,
                extraKeys = listOf("com.carlink.app.extra.AUTO_PHONE_ADDRESS", "com.carlink.app.extra.AUTO_PHONE_KIND")),
            // HomeLauncher's full-screen notification: a PendingIntent's sender is its creator, CarLink.
            "HomeLauncher notification" to internal.copy(flags = newTask or singleTop or clearTop),
            // switcher/SwitcherController.openHome (floating panel's "Open CarLink").
            "switcher" to internal.copy(flags = newTask or reorder),
            // ui/home/CarPlayWaitingContent.homeIntent (CarPlay waiting view: dismiss, fix, phones, report).
            "CarPlay waiting view" to internal.copy(flags = newTask or reorder),
            // DiPlay CarPlayHostActivity's home button (CarPlayHostIntegration.homeIntent, no page).
            "CarPlay home button" to internal,
            // DiAuto AapProjectionActivity exit menu "CarLink", WifiDirectManager, AapService notification and
            // boot starts: the ":aa" process has CarLink's package name.
            "Android Auto home" to internal.copy(flags = newTask or reorder),
            "Android Auto notification" to internal.copy(flags = newTask or clearTop),
            "Android Auto boot start" to internal.copy(flags = newTask or clearTop, extraKeys = listOf("launch_source")),
            // HomeActivity.carSettingsIntent (car tile) and DiPlay pages carry a page extra.
            "car tile Settings" to internal.copy(hasPage = true, flags = newTask or reorder, extraKeys = listOf("page")),
            "CarPlay page" to internal.copy(hasPage = true, extraKeys = listOf("page")),
            // No action and Android did not say who sent it: not known to be the driver.
            "unknown sender" to internal.copy(referrer = null),
            "the system itself" to internal.copy(referrer = "android"),
        )
        paths.forEach { (name, launch) ->
            assertFalse(name, opens(connected(carPlay), launch))
            assertFalse(name, opens(connected(androidAuto), launch))
        }
    }

    @Test
    fun logLineShowsWhatTheSenderSent() {
        val wheel = launcher.copy(categories = setOf("android.intent.category.DEFAULT"), referrer = "com.syu.ms",
            explicit = true, flags = 0x10000000 or 0x00200000, extraKeys = listOf("key_code", "from"))
        val decision = LaunchIntoProjection.decide(wheel, recreated = false, session = connected(carPlay), projectionsInFront = emptySet())
        assertEquals(LaunchIntoProjection.Decision.PROJECTION, decision)
        assertEquals(
            "HomeActivity started (new intent): action=MAIN categories=[DEFAULT] explicit=yes flags=[NEW_TASK,RESET_TASK_IF_NEEDED] " +
                "extras=[key_code,from] from=com.syu.ms -> projection",
            LaunchIntoProjection.logLine("new intent", wheel, decision),
        )
        val home = LaunchIntoProjection.decide(internal, false, SessionState.Idle, emptySet())
        assertEquals(LaunchIntoProjection.Decision.NOT_THE_DRIVER, home)
        assertEquals(
            "HomeActivity started (create): action=none categories=[] explicit=yes flags=[] extras=[] from=CarLink -> Home (not opened by the driver)",
            LaunchIntoProjection.logLine("create", internal, home),
        )
        assertEquals("HomeActivity started (create): no intent -> Home (no intent)",
            LaunchIntoProjection.logLine("create", null, LaunchIntoProjection.Decision.NO_INTENT))
    }

    private companion object {
        const val OWN = "com.carlink.app.hudtest"
    }
}
