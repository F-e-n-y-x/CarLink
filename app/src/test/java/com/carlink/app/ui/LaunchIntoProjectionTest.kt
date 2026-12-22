package com.carlink.app.ui

import com.carlink.core.connection.FailureReason
import com.carlink.core.connection.ProgressStage
import com.carlink.core.connection.SessionRequest
import com.carlink.core.connection.SessionState
import com.carlink.core.connection.SessionState.Phase
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.settings.WirelessPath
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
        assertFalse(opens(connected(carPlay), launcher.copy(action = null, categories = emptySet())))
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
}
