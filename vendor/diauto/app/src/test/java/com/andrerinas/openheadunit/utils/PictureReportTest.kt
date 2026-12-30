package com.andrerinas.openheadunit.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class PictureReportTest {
    private val light = 0xFFE0E0E0.toInt()

    // The photo of CarLink #174: a light screen with one thin line near the bottom.
    @Test fun anEmptyPictureWithOneThinLineIsRecognised() {
        val pixels = IntArray(90 * 160) { if (it / 90 == 150) 0xFF000000.toInt() else light }
        assertEquals("224/0% 224/0% 224/0% 224/0% 224/0% 224/0% 224/0% 224/0% 224/0% 224/6%",
            PictureReport.bands(pixels, 90, 160))
    }

    @Test fun aDrawnPictureHasDetailEverywhere() {
        val pixels = IntArray(90 * 160) { if (it % 3 == 0) 0xFF000000.toInt() else light }
        assertEquals(List(10) { "224/33%" }.joinToString(" "), PictureReport.bands(pixels, 90, 160))
    }
}
