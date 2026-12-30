package com.andrerinas.openheadunit.utils

import android.app.Application
import android.content.Context
import com.andrerinas.openheadunit.HostIntegration
import com.andrerinas.openheadunit.utils.SessionShapePolicy.Size
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

/**
 * CarLink #174: a 1200x1920 portrait stereo (240 dpi) keeps a climate bar no app can cover. Android reports a
 * 1200x1920 window, but the projection's surface is 1200x1576. Full screen, the surface was measured and then
 * thrown away as a "stale cached anchor", and Android Auto was told 1200x1920 (margin 192 instead of 501).
 * A cached size that is not this screen's own surface must still never shrink the anchor (BYD DiLink).
 */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE, qualifiers = "w800dp-h1280dp-port-hdpi")
class HeadUnitScreenConfigRealWindowTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val metrics get() = context.resources.displayMetrics
    private val config = HeadUnitScreenConfig
    private val claimedStrip = HostIntegration.claimHiddenBottomStrip

    @Before fun newlyStartedApp() {
        context.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        config.resetForTest()
        HostIntegration.claimHiddenBottomStrip = false // every stereo but BYD DiLink
    }

    @After fun restore() {
        HostIntegration.claimHiddenBottomStrip = claimedStrip
        config.resetForTest()
    }

    private fun settings() = Settings(context).apply {
        resolutionId = 0
        fullscreenMode = Settings.FullscreenMode.IMMERSIVE
    }

    /** AapProjectionActivity.onSurfaceChanged: the surface as it was measured, and remembered. */
    private fun surface(settings: Settings, w: Int, h: Int): Boolean {
        val changed = config.surfaceMeasured(w, h)
        if (changed) remember(settings, w, h)
        return changed
    }

    private fun remember(settings: Settings, w: Int, h: Int) {
        settings.cachedSurfaceWidth = w
        settings.cachedSurfaceHeight = h
        settings.cachedSurfaceSettingsHash = config.computeSettingsHash(settings)
    }

    /** ServiceDiscoveryResponse.makeProto. */
    private fun announce(settings: Settings) {
        config.init(context, metrics, settings)
        config.beginSession()
    }

    // The session of 2026-12-24 15:44:53, call for call.
    @Test fun theFirstSessionIsAnnouncedForTheWindowTheBarLeaves() {
        val settings = settings()
        config.init(context, metrics, settings)
        assertEquals(192, config.getHeightMargin())

        assertTrue(surface(settings, 1200, 1576))
        config.lockResolution()
        announce(settings)

        assertEquals(Size(1200, 1576), config.sessionShape()?.canvas)
        assertEquals(501, config.getHeightMargin())
        assertEquals(0, config.getWidthMargin())
        assertEquals(1576, config.getUsableHeight())

        // The scale update the first picture makes must not go back to the full screen either.
        config.init(context, metrics, settings)
        assertEquals(1576, config.getUsableHeight())
    }

    @Test fun theNextSessionInTheSameProcessIsAnnouncedForItToo() {
        val settings = settings()
        config.init(context, metrics, settings)
        surface(settings, 1200, 1576)
        announce(settings)
        config.unlockResolution()
        config.surfaceGone()

        config.init(context, metrics, settings) // the new projection screen, before its surface
        surface(settings, 1200, 1576)
        announce(settings)

        assertEquals(Size(1200, 1576), config.sessionShape()?.canvas)
        assertEquals(501, config.getHeightMargin())
    }

    // DiLink: a size remembered while the window was clamped, and no surface of this screen that confirms it.
    @Test fun aRememberedSizeNoSurfaceConfirmsStillGivesWayToTheWindow() {
        val settings = settings()
        config.init(context, metrics, settings)
        surface(settings, 1200, 1576)
        config.surfaceGone()

        config.init(context, metrics, settings)
        config.beginSession()

        assertEquals(Size(1200, 1920), config.sessionShape()?.canvas)
        assertEquals(192, config.getHeightMargin())
    }

    // BydFullscreen forces the container back to the window's height, so a clamped surface is passing there.
    @Test fun aScreenWhoseHiddenStripIsClaimedAlwaysUsesTheWindow() {
        HostIntegration.claimHiddenBottomStrip = true
        val settings = settings()
        config.init(context, metrics, settings)
        surface(settings, 1200, 1576)
        announce(settings)

        assertEquals(Size(1200, 1920), config.sessionShape()?.canvas)
    }

    @Test fun aWindowThatGrowsUnderTheSessionIsFollowed() {
        val settings = settings()
        config.init(context, metrics, settings)
        surface(settings, 1200, 1576)
        announce(settings)

        assertTrue(surface(settings, 1200, 1920)) // the bar went away
        assertEquals(1920, config.getUsableHeight())
        assertEquals(192, config.getHeightMargin())
        config.init(context, metrics, settings)
        assertEquals(1920, config.getUsableHeight())
        assertEquals(Size(1080, 1920), config.sessionShape()?.resolution) // the phone still sends this
    }

    // The keyboard takes its share as an inset: the smaller view is no new window.
    @Test fun aSurfaceTheInsetsExplainChangesNothing() {
        val settings = settings()
        config.init(context, metrics, settings)
        announce(settings)
        config.updateInsets(0, 0, 0, 600)

        assertFalse(surface(settings, 1200, 1320))
        config.updateInsets(0, 0, 0, 0)
        assertFalse(surface(settings, 1200, 1920))
        assertEquals(1920, config.getUsableHeight())
    }

    // "Avoid the notch": the cutout is an inset, and the surface is what cutout and bar leave together.
    @Test fun aCutoutDoesNotHideTheBar() {
        val settings = settings().apply { fullscreenMode = Settings.FullscreenMode.IMMERSIVE_WITH_NOTCH }
        config.init(context, metrics, settings)
        config.updateInsets(0, 60, 0, 0)
        assertTrue(surface(settings, 1200, 1516))
        announce(settings)

        assertEquals(1516, config.getUsableHeight())
        assertEquals(Size(1200, 1516), config.sessionShape()?.canvas)
    }

    // The bar leaves exactly the picture's own height, which used to be taken for a fixed-size surface.
    @Test fun aSurfaceOfThePicturesOwnWidthIsMeasuredToo() {
        val settings = settings()
        config.init(context, metrics, settings)
        assertTrue(surface(settings, 1080, 1920))
        assertEquals(1080, config.getUsableWidth())
    }

    @Test fun aTurnedWindowDoesNotKeepTheOldShape() {
        val settings = settings()
        config.init(context, metrics, settings)
        surface(settings, 1200, 1576)
        remember(settings, 1576, 1200) // CarLink #31: the other orientation's size under a matching hash

        config.init(context, metrics, settings)

        assertEquals(1200, config.getUsableWidth())
        assertEquals(1920, config.getUsableHeight())
    }
}

/** The same on a landscape stereo: DiLink 5.1's 1920x984 clamp, and a landscape bar that stays. */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE, qualifiers = "w1920dp-h1080dp-land-mdpi")
class HeadUnitScreenConfigRealWindowLandscapeTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val config = HeadUnitScreenConfig
    private val claimedStrip = HostIntegration.claimHiddenBottomStrip

    @Before fun newlyStartedApp() {
        context.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        config.resetForTest()
        HostIntegration.claimHiddenBottomStrip = false
    }

    @After fun restore() {
        HostIntegration.claimHiddenBottomStrip = claimedStrip
        config.resetForTest()
    }

    private fun measured(settings: Settings, w: Int, h: Int): Boolean = config.surfaceMeasured(w, h).also {
        if (it) {
            settings.cachedSurfaceWidth = w
            settings.cachedSurfaceHeight = h
            settings.cachedSurfaceSettingsHash = config.computeSettingsHash(settings)
        }
    }

    // 1080 is also the picture's height, which updateSurfaceDimensions ignores as "matches negotiated".
    @Test fun aClampedWindowThatGrowsToThePicturesOwnSizeLosesItsMargin() {
        val settings = Settings(context).apply { resolutionId = 0; fullscreenMode = Settings.FullscreenMode.IMMERSIVE }
        val metrics = context.resources.displayMetrics
        config.init(context, metrics, settings)
        measured(settings, 1920, 984)
        config.init(context, metrics, settings)
        config.beginSession()
        assertEquals(96, config.getHeightMargin())

        assertTrue(measured(settings, 1920, 1080))

        assertEquals(0, config.getHeightMargin())
        assertEquals(1080, config.getUsableHeight())
    }
}
