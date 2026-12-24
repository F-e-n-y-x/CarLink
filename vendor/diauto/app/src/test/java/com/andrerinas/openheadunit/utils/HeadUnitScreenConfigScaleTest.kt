package com.andrerinas.openheadunit.utils

import android.app.Application
import android.content.Context
import com.andrerinas.openheadunit.aap.TouchCoordinateMapper
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

/**
 * The projection view stretches the negotiated frame over the window and then applies getScaleX/Y; the
 * phone's canvas (frame less margins) must then fill the window exactly, at one scale on both axes.
 * CarLink #174: a 1200x1920 portrait head unit whose window is 1200x1576 got 1080x1920 drawn 11 % too wide.
 */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE, qualifiers = "w800dp-h1280dp-port-hdpi")
class HeadUnitScreenConfigScaleTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val metrics get() = context.resources.displayMetrics

    @Before fun newlyStartedApp() {
        context.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        HeadUnitScreenConfig.resetForTest()
    }

    /** The canvas as shown in a [viewW] x [viewH] window: width, height. */
    private fun shownCanvas(viewW: Int, viewH: Int): Pair<Float, Float> {
        val c = HeadUnitScreenConfig
        val fw = c.getNegotiatedWidth(); val fh = c.getNegotiatedHeight()
        return Pair(viewW.toFloat() / fw * c.getScaleX() * (fw - c.getWidthMargin()),
            viewH.toFloat() / fh * c.getScaleY() * (fh - c.getHeightMargin()))
    }

    private fun assertFills(what: String, viewW: Int, viewH: Int) {
        val (w, h) = shownCanvas(viewW, viewH)
        // Margins are whole pixels of the frame, so allow a frame pixel's worth of rounding.
        assertEquals("$what: width", viewW.toFloat(), w, 3f)
        assertEquals("$what: height", viewH.toFloat(), h, 3f)
    }

    /**
     * A tap at window point ([x], [y]) must reach the canvas point drawn under it. The drawn point comes from
     * the view's own transform (frame stretched over the window, scaled about the centre by getScaleX/Y, the
     * canvas centred in the frame); the sent point from TouchCoordinateMapper as AapProjectionActivity calls it.
     */
    private fun assertTouchHits(what: String, viewW: Int, viewH: Int, stretch: Boolean) {
        val c = HeadUnitScreenConfig
        val fw = c.getNegotiatedWidth(); val fh = c.getNegotiatedHeight()
        val mw = c.getWidthMargin(); val mh = c.getHeightMargin()
        for ((x, y) in listOf(0f to 0f, viewW / 4f to viewH / 3f, viewW / 2f to viewH / 2f, viewW.toFloat() to viewH.toFloat())) {
            val drawnX = fw / 2f + (x - viewW / 2f) / c.getScaleX() * fw / viewW - mw / 2f
            val drawnY = fh / 2f + (y - viewH / 2f) / c.getScaleY() * fh / viewH - mh / 2f
            val sent = TouchCoordinateMapper.map(x, y, viewW.toFloat(), viewH.toFloat(), fw, fh, mw.toFloat(), mh.toFloat(),
                TouchCoordinateMapper.canvasFillsView(c.forcedScale, stretch), hudMirroring = false)
            assertEquals("$what: tap x at $x", drawnX, sent.x.toFloat(), 3f)
            assertEquals("$what: tap y at $y", drawnY, sent.y.toFloat(), 3f)
        }
    }

    @Test fun aPortraitWindowShorterThanTheFrameIsFilledWithoutStretching() {
        for (stretch in listOf(true, false)) for (res in listOf(0, 3)) {
            HeadUnitScreenConfig.resetForTest()
            val s = Settings(context).apply { resolutionId = res; fullscreenMode = Settings.FullscreenMode.IMMERSIVE; stretchToFill = stretch }
            HeadUnitScreenConfig.init(context, metrics, s)
            HeadUnitScreenConfig.beginSession()
            assertFills("1200x1920 res=$res stretch=$stretch", 1200, 1920)

            HeadUnitScreenConfig.updateSurfaceDimensions(1200, 1576) // a bar the projection cannot hide
            assertFills("1200x1576 res=$res stretch=$stretch", 1200, 1576)
            assertTouchHits("1200x1576 res=$res stretch=$stretch", 1200, 1576, stretch)
        }
    }

    @Test fun everyWindowIsFilledAtOneScale() {
        val windows = listOf(1200 to 1576, 1200 to 1920, 1080 to 1920, 1000 to 1500, 720 to 1280, 800 to 1280,
            1920 to 1080, 1920 to 1200, 1920 to 984, 1920 to 720, 1280 to 720, 1024 to 600, 800 to 480, 2560 to 1600)
        for (stretch in listOf(true, false)) for ((w, h) in windows) {
            HeadUnitScreenConfig.resetForTest()
            val s = Settings(context).apply { resolutionId = 0; fullscreenMode = Settings.FullscreenMode.IMMERSIVE; stretchToFill = stretch }
            HeadUnitScreenConfig.init(context, metrics, s)
            HeadUnitScreenConfig.adoptWindow(w, h)
            assertFills("${w}x$h stretch=$stretch (${HeadUnitScreenConfig.negotiatedResolutionType})", w, h)
            assertTouchHits("${w}x$h stretch=$stretch (${HeadUnitScreenConfig.negotiatedResolutionType})", w, h, stretch)
        }
    }

    /**
     * Every Picture choice (Automatic, Best, Balanced, Light) in every window: the picture keeps its shape, fills
     * the window and takes taps where they are drawn, also when the stream is smaller than the window.
     */
    @Test fun everyPictureChoiceKeepsItsShapeInEveryWindow() {
        val windows = listOf(1200 to 1576, 1200 to 1920, 1080 to 1920, 1000 to 1500, 768 to 1024, 720 to 1280, 800 to 1280,
            600 to 1024, 1920 to 1080, 1920 to 1200, 1920 to 984, 1920 to 720, 1920 to 480, 1280 to 480, 1280 to 720,
            1280 to 800, 1024 to 768, 1024 to 600, 1024 to 552, 950 to 1080, 800 to 480, 2000 to 1200, 2560 to 1600)
        val wrong = mutableListOf<String>()
        for ((choice, res) in listOf("Automatic" to 0, "Best" to 3, "Balanced" to 2, "Light" to 1)) for ((w, h) in windows) {
            val c = HeadUnitScreenConfig
            c.resetForTest()
            val s = Settings(context).apply { resolutionId = res; fullscreenMode = Settings.FullscreenMode.IMMERSIVE }
            c.init(context, metrics, s)
            c.adoptWindow(w, h)
            val what = "$choice ${w}x$h (${c.negotiatedResolutionType}, margins ${c.getWidthMargin()}x${c.getHeightMargin()})"
            val x = w.toFloat() / c.getNegotiatedWidth() * c.getScaleX()
            val y = h.toFloat() / c.getNegotiatedHeight() * c.getScaleY()
            if (kotlin.math.abs(x / y - 1f) > 0.006f) wrong += "$what: $x across, $y down"
            else {
                assertFills(what, w, h)
                assertTouchHits(what, w, h, stretch = true)
            }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** Streams at least as large as the window keep the margins they had: nothing changes on those stereos. */
    @Test fun aLargerStreamKeepsItsMargins() {
        for ((window, margins) in listOf((1920 to 720) to (0 to 360), (1024 to 600) to (256 to 120),
            (1280 to 800) to (640 to 280), (800 to 1280) to (280 to 640), (1920 to 1080) to (0 to 0), (1280 to 480) to (0 to 240))) {
            val c = HeadUnitScreenConfig
            c.resetForTest()
            c.init(context, metrics, Settings(context).apply { resolutionId = 0; fullscreenMode = Settings.FullscreenMode.IMMERSIVE })
            c.adoptWindow(window.first, window.second)
            assertEquals("$window", margins, c.getWidthMargin() to c.getHeightMargin())
        }
    }

    @Test fun touchFollowsTheDrawnCanvas() {
        // Scaled view: the canvas fills the view whatever "Stretch to fill" says.
        assertEquals(true, TouchCoordinateMapper.canvasFillsView(forcedScale = false, stretchToFill = true))
        assertEquals(true, TouchCoordinateMapper.canvasFillsView(forcedScale = false, stretchToFill = false))
        // Legacy forced-scale SurfaceView: on = aspect-centred with bars, off = stretched to the screen.
        assertEquals(false, TouchCoordinateMapper.canvasFillsView(forcedScale = true, stretchToFill = true))
        assertEquals(true, TouchCoordinateMapper.canvasFillsView(forcedScale = true, stretchToFill = false))
    }
}
