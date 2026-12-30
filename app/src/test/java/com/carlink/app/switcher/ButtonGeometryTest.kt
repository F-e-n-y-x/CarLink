package com.carlink.app.switcher

import com.carlink.core.core.Engine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The floating button rests where it is dropped, stays inside the bars and edges, and is kept per engine. */
class ButtonGeometryTest {
    // A 1920×1080 head unit in landscape: 100px button, 10px edge, a 40px status bar.
    private val lhd = ButtonGeometry(1920, 1080, button = 100, edge = 10, rightHandDrive = false,
        insets = SafeInsets(top = 40))
    private val rhd = lhd.copy(rightHandDrive = true)

    @Test fun restsWhereItIsDropped() {
        assertEquals(Spot(900, 500), lhd.snapClear(900, 500))
        assertEquals(Spot(300, 60), lhd.snapClear(300, 60))
    }

    @Test fun goesAllTheWayToEitherSide() {
        // #130: a drop on the driver's side (over CarPlay's dock) rests there, just the edge away.
        assertEquals(Spot(20, 500), lhd.snapClear(20, 500))
        assertEquals(Spot(10, 500), lhd.snapClear(0, 500))
        assertEquals(Spot(1920 - 10 - 100, 500), lhd.snapClear(1900, 500))
        assertEquals(Spot(10, 500), rhd.snapClear(0, 500))
        assertEquals(Spot(1920 - 10 - 100, 500), rhd.snapClear(1850, 500))
    }

    @Test fun slidesClearOfTheBarsAndTheEdges() {
        assertEquals(40 + 10, lhd.snapClear(900, 0).y)
        assertEquals(1080 - 10 - 100, lhd.snapClear(900, 2000).y)
        val bars = lhd.copy(insets = SafeInsets(left = 200, right = 80, top = 40, bottom = 90))
        assertEquals(200 + 10, bars.snapClear(0, 500).x)
        assertEquals(1920 - 80 - 10 - 100, bars.snapClear(5000, 500).x)
        assertEquals(1080 - 90 - 10 - 100, bars.snapClear(900, 5000).y)
    }

    @Test fun portraitGoesAllTheWayDown() {
        val portrait = ButtonGeometry(1080, 1920, button = 100, edge = 10, rightHandDrive = false)
        assertEquals(Spot(10, 1920 - 10 - 100), portrait.snapClear(0, 1900))
        assertEquals(Spot(1080 - 10 - 100, 10), portrait.snapClear(2000, 0))
    }

    @Test fun neverRestsUnderABarOrOffScreen() {
        for (g in listOf(lhd, rhd, ButtonGeometry(1080, 2400, 147, 21, false, SafeInsets(top = 80, bottom = 63)))) {
            for (x in -50..g.screenWidth step 41) for (y in -50..g.screenHeight step 53) {
                val p = g.snapClear(x, y)
                assertTrue("$g $x,$y → $p", p.x >= g.edge && p.x + g.button <= g.screenWidth - g.edge)
                assertTrue("$g $x,$y → $p", p.y >= g.insets.top + g.edge && p.y + g.button <= g.screenHeight - g.insets.bottom - g.edge)
            }
        }
    }

    // A 1920×1080 stereo with a 40px status bar on top and a 90px navigation bar on the left.
    private val stereoBars = ScreenBars(statusBar = SafeInsets(top = 40), navigationBar = SafeInsets(left = 90))

    @Test fun overAFullScreenProjectionTheButtonGoesUpToTheTop() {
        // #130: CarPlay / Android Auto hid both bars, so only the edge is kept.
        val hidden = stereoBars.copy(statusBarShown = false, navigationBarShown = false)
        assertEquals(SafeInsets(), hidden.keepClear(projectionInFront = true))
        val immersive = lhd.copy(insets = hidden.keepClear(projectionInFront = true))
        assertEquals(Spot(10, 10), immersive.snapClear(0, 0))
        assertEquals(Spot(10, 10), immersive.fromFraction(0f, 0f))
    }

    @Test fun barsOnScreenStillCountOverAProjection() {
        // Android Auto's "Keep the status bar": only the hidden navigation bar is dropped.
        val statusKept = stereoBars.copy(navigationBarShown = false)
        assertEquals(SafeInsets(top = 40), statusKept.keepClear(projectionInFront = true))
        assertEquals(SafeInsets(left = 90, top = 40), stereoBars.keepClear(projectionInFront = true))
    }

    @Test fun carLinksScreensKeepEveryBarClear() {
        // On Home (or with the bars merely swiped away) the button stays below the status bar, as before.
        val hidden = stereoBars.copy(statusBarShown = false, navigationBarShown = false)
        assertEquals(SafeInsets(left = 90, top = 40), hidden.keepClear(projectionInFront = false))
        assertEquals(40 + 10, lhd.copy(insets = hidden.keepClear(projectionInFront = false)).snapClear(900, 0).y)
    }

    @Test fun theCutOutAlwaysCounts() {
        val notch = ScreenBars(statusBar = SafeInsets(top = 40), cutout = SafeInsets(top = 60), statusBarShown = false)
        assertEquals(SafeInsets(top = 60), notch.keepClear(projectionInFront = true))
    }

    @Test fun dragIsKeptOnScreen() {
        assertEquals(Spot(0, 0), lhd.clampDrag(-40, -40))
        assertEquals(Spot(1920 - 100, 1080 - 100), lhd.clampDrag(9999, 9999))
        assertEquals(Spot(30, 800), lhd.clampDrag(30, 800))
    }

    @Test fun storedSpotRoundTripsAndFollowsAScreenChange() {
        val spot = lhd.snapClear(1000, 600)
        val (fx, fy) = lhd.fractionOf(spot)
        assertEquals(spot, lhd.fromFraction(fx, fy))
        // The same spot on a smaller screen keeps its relative place and stays clear.
        val small = lhd.copy(screenWidth = 1280, screenHeight = 720)
        val moved = small.fromFraction(fx, fy)
        assertEquals(small.snapClear(moved.x, moved.y), moved)
    }

    @Test fun firstSpotIsOnThePassengersSide() {
        assertTrue(lhd.default().x > 1920 / 2)
        assertTrue(rhd.default().x < 1920 / 2)
        assertEquals(rhd.default(), rhd.snapClear(rhd.default().x, rhd.default().y))
    }

    @Test fun positionIsKeptPerEngineAndOrientation() {
        val keys = listOf(Engine.CARPLAY, Engine.ANDROID_AUTO).flatMap { e -> listOf(true, false).map { SwitcherRules.positionKey(e, it) } }
        assertEquals(4, keys.toSet().size)
        assertEquals("carplay_land", SwitcherRules.positionKey(Engine.CARPLAY, true))
        assertNotEquals(SwitcherRules.positionKey(Engine.CARPLAY, true), SwitcherRules.positionKey(Engine.ANDROID_AUTO, true))
    }

    @Test fun panelOpensOnTheSideWithMoreRoom() {
        val insets = SafeInsets(top = 40)
        // Button on the right: the panel opens to its left, level with it.
        val right = panelSpot(Spot(1700, 400), 100, 500, 300, 1920, 1080, insets, 16)
        assertEquals(Spot(1700 - 16 - 500, 400 + 50 - 150), right)
        // Button on the left: to its right.
        assertEquals(200 + 100 + 16, panelSpot(Spot(200, 400), 100, 500, 300, 1920, 1080, insets, 16).x)
        // Near the top or bottom, it stays on screen and below the status bar.
        assertEquals(40 + 16, panelSpot(Spot(1700, 0), 100, 500, 700, 1920, 1080, insets, 16).y)
        assertEquals(1080 - 16 - 700, panelSpot(Spot(1700, 980), 100, 500, 700, 1920, 1080, insets, 16).y)
        // A narrow screen: kept inside even if it then covers the button.
        assertEquals(16, panelSpot(Spot(150, 400), 100, 380, 300, 400, 860, SafeInsets(), 16).x)
    }
}
