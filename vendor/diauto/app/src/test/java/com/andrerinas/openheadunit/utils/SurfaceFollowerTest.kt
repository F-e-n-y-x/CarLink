package com.andrerinas.openheadunit.utils

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.andrerinas.openheadunit.HostIntegration
import com.andrerinas.openheadunit.aap.TouchCoordinateMapper
import com.andrerinas.openheadunit.utils.SessionShapePolicy.Size
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/** CarLink #174: the projection's surface through a session, in the order the app reports it. */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE, qualifiers = "w800dp-h1280dp-port-hdpi")
class SurfaceFollowerTest {
    class Screen : Activity() {
        var small = false
        override fun isInPictureInPictureMode() = small
    }

    private lateinit var screen: Screen
    private lateinit var settings: Settings
    private lateinit var follower: SurfaceFollower
    private val config = HeadUnitScreenConfig
    private val claimedStrip = HostIntegration.claimHiddenBottomStrip
    private var keyboard = false
    private var front = true
    private var running = true
    private var redraws = false
    private val sent = mutableListOf<List<Int>>()

    @Before fun newlyStartedApp() {
        config.resetForTest()
        HostIntegration.claimHiddenBottomStrip = false
        screen = Robolectric.buildActivity(Screen::class.java).get()
        screen.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        settings = Settings(screen).apply { resolutionId = 0; fullscreenMode = Settings.FullscreenMode.IMMERSIVE }
        follower = SurfaceFollower(Handler(Looper.getMainLooper()),
            covered = { screen.small || keyboard }, inFront = { front }, reshaped = { redraws },
            adopted = { w, h ->
                settings.cachedSurfaceWidth = w
                settings.cachedSurfaceHeight = h
                settings.cachedSurfaceSettingsHash = config.computeSettingsHash(settings)
            },
            tell = { if (running) sent += it; running })
        config.surfaceGone()
        scale()
    }

    @After fun restore() {
        HostIntegration.claimHiddenBottomStrip = claimedStrip
        config.resetForTest()
    }

    /** ProjectionViewScaler.updateScale, which every size and insets report ends in. */
    private fun scale() = config.init(screen, screen.resources.displayMetrics, settings)
    private fun surface(w: Int, h: Int) { follower.report(w, h); scale() }
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun announce() { scale(); config.beginSession() }
    private fun session(w: Int, h: Int) { surface(w, h); announce(); pass(2_000); sent.clear() }

    /** The tap at y=394 of the 1576 px window: the phone drew canvas row 355 there (394 / 1576 of 1419). */
    private fun assertTapsLand() {
        val y = TouchCoordinateMapper.map(600f, 394f, 1200f, 1576f, 1080, 1920, config.getWidthMargin().toFloat(),
            config.getHeightMargin().toFloat(), stretchToFill = true, hudMirroring = false).y
        assertEquals(355f, y.toFloat(), 1f)
    }

    private fun assertStillThe1576Window() {
        assertEquals(1576, config.getUsableHeight())
        assertEquals(501, config.getHeightMargin())
        assertTapsLand()
        assertEquals(emptyList<List<Int>>(), sent)
    }

    @Test fun theKeyboardChangesNothing() {
        session(1200, 1576)

        keyboard = true
        config.updateInsets(0, 0, 0, 256) // SystemUI's insets listener, then its onInsetsChanged, then the layout
        scale()
        surface(1200, 1320)
        assertEquals(501, config.getHeightMargin())
        pass(5_000)
        scale()
        assertEquals(501, config.getHeightMargin())

        keyboard = false
        config.updateInsets(0, 0, 0, 0)
        scale()
        surface(1200, 1576)
        assertStillThe1576Window()
        pass(5_000)
        assertStillThe1576Window()
    }

    @Test fun pictureInPictureAndBackChangesNothing() {
        session(1200, 1576)

        screen.small = true
        surface(300, 533)
        pass(5_000)
        scale()
        assertEquals(501, config.getHeightMargin())

        screen.small = false
        scale() // before the layout that brings the size back
        surface(1200, 1576)
        assertStillThe1576Window()
        pass(5_000)
        assertStillThe1576Window()
    }

    // A full-screen stereo has no measured size to fall back on: the small window itself must not be taken.
    @Test @Config(qualifiers = "w200dp-h355dp-port-hdpi") fun aSmallWindowIsNeverTheScreen() {
        config.adoptWindow(1200, 1920)
        config.beginSession()
        screen.small = true
        scale()
        assertEquals(1920, config.getUsableHeight())
    }

    @Test fun aDraggedWindowIsSentOnceAfterItSettles() {
        session(1200, 1000)
        for (h in 1010..1500 step 10) { surface(1200, h); pass(50) }
        assertEquals(emptyList<List<Int>>(), sent)
        pass(2_000)
        assertEquals(1, sent.size)
        assertEquals(1500, config.getUsableHeight())
        assertEquals(config.margins(), sent.single())
    }

    @Test fun aBarThatLeavesAndComesBackIsFollowedBothWays() {
        session(1200, 1576)
        surface(1200, 1920)
        pass(2_000)
        surface(1200, 1576)
        pass(2_000)
        scale()

        assertEquals(listOf(192, 501), sent.map { it[1] + it[3] })
        assertEquals(1576, config.getUsableHeight())
        assertTapsLand()
    }

    @Test fun aBarThatOnlyPassesSendsNothing() {
        session(1200, 1576)
        surface(1200, 1920)
        pass(300)
        surface(1200, 1576)
        pass(5_000)
        assertStillThe1576Window()
    }

    @Test fun aSizeBehindAnotherAppWaitsUntilThisScreenIsBack() {
        session(1200, 1576)
        front = false
        surface(1200, 1920)
        pass(5_000)
        assertEquals(emptyList<List<Int>>(), sent)
        front = true
        follower.check()
        pass(2_000)
        assertEquals(1, sent.size)
    }

    @Test fun aSizeFromBeforeTheTransportIsSentOnceItRuns() {
        surface(1200, 1576)
        announce()
        running = false
        surface(1200, 1920)
        pass(2_000)
        assertEquals(emptyList<List<Int>>(), sent)
        running = true
        follower.check()
        pass(2_000)
        assertEquals(listOf(192), sent.map { it[1] + it[3] })
    }

    @Test fun aSessionThatIsRedrawnIsNotToldMargins() {
        session(1200, 1576)
        redraws = true
        surface(1200, 1920)
        pass(5_000)
        assertEquals(emptyList<List<Int>>(), sent)
    }

    // DiLink clamps the window for a moment; its container is forced back.
    @Test fun aClampedDiLinkSurfaceIsNotFollowed() {
        HostIntegration.claimHiddenBottomStrip = true
        session(1200, 1920)
        surface(1200, 1824)
        pass(5_000)
        assertEquals(emptyList<List<Int>>(), sent)
        assertEquals(1920, config.getUsableHeight())
    }

    @Test fun aSurfaceThatGrowsBeforeTheAnnouncementIsAnnouncedAsItIs() {
        surface(1200, 1576)
        assertTrue(follower.msUntilSteady(1200, 1920) in 1..SurfaceFollower.STEADY_MS)
        pass(100)
        surface(1200, 1920)
        assertEquals(0L, follower.msUntilSteady(1200, 1920)) // fills its window: no delay
        announce()
        assertEquals(Size(1200, 1920), config.sessionShape()?.canvas)
        assertEquals(192, config.getHeightMargin())
        pass(5_000)
        assertEquals(emptyList<List<Int>>(), sent)
    }

    @Test fun aBarThatStaysHoldsTheAnnouncementBackOnlyBriefly() {
        surface(1200, 1576)
        pass(SurfaceFollower.STEADY_MS)
        assertEquals(0L, follower.msUntilSteady(1200, 1920))
        for (h in listOf(1500, 1510, 1520, 1530, 1540)) { surface(1200, h); pass(200) }
        assertEquals("a surface that never rests must not block the start", 0L, follower.msUntilSteady(1200, 1920))
    }
}
