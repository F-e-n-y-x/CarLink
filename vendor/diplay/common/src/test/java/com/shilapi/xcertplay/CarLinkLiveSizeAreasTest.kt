package com.shilapi.xcertplay

// CarLink (new file): the interface-size variants of CarPlayViewAreas (live size changes).

import com.shilapi.xcertplay.CarPlayViewAreas.Kind
import com.shilapi.xcertplay.airplay.AirPlayInfoPlist.DOCK_EDGE_BOTTOM
import com.shilapi.xcertplay.airplay.AirPlayInfoPlist.DOCK_EDGE_DRIVER_SIDE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarLinkLiveSizeAreasTest {
    private val widths = listOf(350, 300, 220)

    private fun square(sessionMm: Int = 300, dock: CarPlayDock = CarPlayDock.AUTOMATIC, sidePanel: Boolean = false) =
        CarPlayViewAreas.build(1920, 1920, listOf(
            CarPlayViewAreas.Screen(1920, 1200, portrait = false),
            CarPlayViewAreas.Screen(1200, 1920, portrait = true),
        ), dock, splitWindow = { null }, startPortrait = false, sidePanel = sidePanel,
            sizeWidthsMm = widths, sessionWidthMm = sessionMm)!!

    @Test
    fun aMediumSessionDeclaresALargeAreaPerScreenAfterItsOwn() {
        val areas = square()
        assertEquals(listOf(1920 to 1200, 1200 to 1920, 1408 to 880, 892 to 1428), areas.areas.map { it.width to it.height })
        assertEquals(0, areas.current)
        assertEquals(1f, areas.sizeFactor)
    }

    @Test
    fun aSmallSessionDeclaresMediumAndLarge() {
        val areas = square(sessionMm = 350)
        assertEquals(6, areas.areas.size)
        assertEquals(1644 to 1028, areas.areas[areas.sizeVariant(300)!!].let { it.width to it.height })
        assertEquals(1206 to 754, areas.areas[areas.sizeVariant(220)!!].let { it.width to it.height })
    }

    @Test
    fun aLargerWidthThanTheSessionsHasNoArea() {
        val areas = square()
        assertNull(areas.sizeVariant(350))
        assertEquals(0, areas.sizeVariant(300))
        assertEquals(2, square(sessionMm = 220).areas.size) // a Large session declares no variants
    }

    @Test
    fun theChosenSizeSurvivesATurnAndGoesBack() {
        val areas = square()
        areas.use(areas.sizeVariant(220)!!)
        val portrait = areas.indexFor(1200, 1920, splitScreen = false, portrait = true)!!
        assertEquals(892 to 1428, areas.areas[portrait].let { it.width to it.height })
        areas.use(portrait)
        assertEquals(1, areas.sizeVariant(300))
        areas.use(1)
        assertEquals(1, areas.indexFor(1200, 1920, splitScreen = false, portrait = true))
        assertEquals(0, areas.indexFor(1920, 1200, splitScreen = false, portrait = false))
    }

    @Test
    fun theDockKeepsTheSizeAndTheSidePanelKeepsItsOwnLayout() {
        val areas = square(dock = CarPlayDock.DRIVER_SIDE, sidePanel = true)
        val large = areas.sizeVariant(220)!!
        assertEquals(DOCK_EDGE_DRIVER_SIDE, areas.areas[large].dockEdge)
        areas.use(large)
        val moved = areas.withDock(DOCK_EDGE_BOTTOM)!!
        assertEquals(1408 to 880, areas.areas[moved].let { it.width to it.height })
        assertEquals(DOCK_EDGE_BOTTOM, areas.areas[moved].dockEdge)
        val side = areas.sidePanel()!!
        assertEquals(1920 to 1200, areas.layoutArea(side).let { it.width to it.height })
        areas.use(side)
        assertEquals(Kind.SIDE_PANEL, areas.kindOf(areas.current))
        assertNull(areas.sizeVariant(300)) // beside the side panel the size reconnects
    }

    @Test
    fun aPlainCanvasDeclaresAreasOnlyForSizeVariants() {
        // Since 2026-11-22 a plain canvas declares its size areas too, or every size change reconnected.
        assertNull(CarPlayViewAreas.build(2560, 1440, CarPlayDock.AUTOMATIC, splitWindow = null))
        val plain = CarPlayViewAreas.build(2560, 1440, CarPlayDock.AUTOMATIC, splitWindow = null,
            sizeWidthsMm = widths, sessionWidthMm = 300)!!
        assertEquals(0, plain.current)
        assertEquals(1876 to 1056, plain.areas[plain.sizeVariant(220)!!].let { it.width to it.height })
        val docked = CarPlayViewAreas.build(2560, 1440, CarPlayDock.BOTTOM, splitWindow = null,
            sizeWidthsMm = widths, sessionWidthMm = 300)!!
        assertEquals(1, docked.current)
        assertEquals(1876 to 1056, docked.areas[docked.sizeVariant(220)!!].let { it.width to it.height })
    }

    @Test
    fun anUprightSizeNeverGetsNarrowerThanTheIphoneAccepts() {
        // The Samsung of 2026-12-30: Medium asked for 728x1570 and the iPhone showed no CarPlay.
        val mm = listOf(220, 180, 150, 120)
        val upright = CarPlayViewAreas.build(1920, 1920, listOf(
            CarPlayViewAreas.Screen(1920, 800, portrait = false),
            CarPlayViewAreas.Screen(892, 1920, portrait = true),
        ), CarPlayDock.AUTOMATIC, splitWindow = { null }, startPortrait = true,
            sizeWidthsMm = mm, sessionWidthMm = 220)!!
        for (width in mm) {
            assertEquals(892 to 1920, upright.areas[upright.sizeVariant(width)!!].let { it.width to it.height })
        }
        // The chosen size still counts once the screen turns, and landscape sizes are as before.
        upright.use(upright.sizeVariant(180)!!)
        val turned = upright.indexFor(1920, 800, splitScreen = false, portrait = false)!!
        assertEquals(1570 to 654, upright.areas[turned].let { it.width to it.height })
    }

    @Test
    fun aFixedUprightScreenReconnectsForASizeTheIphoneMightRefuse() {
        val stereo = CarPlayViewAreas.build(1080, 1920, CarPlayDock.AUTOMATIC, splitWindow = null,
            sizeWidthsMm = listOf(220, 180, 150, 120), sessionWidthMm = 180)!!
        assertEquals(898 to 1598, stereo.areas[stereo.sizeVariant(150)!!].let { it.width to it.height })
        assertNull(stereo.sizeVariant(120)) // 720 wide: null makes the caller reconnect
        // Already narrower than the limit: its own area stays, and every other size reconnects.
        val narrow = CarPlayViewAreas.build(768, 1024, CarPlayDock.AUTOMATIC, splitWindow = null,
            sizeWidthsMm = listOf(220, 180, 150, 120), sessionWidthMm = 180)!!
        assertEquals(listOf(768 to 1024), narrow.areas.map { it.width to it.height })
        assertNull(narrow.sizeVariant(150))
    }
}
