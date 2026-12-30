package com.carlink.app.i18n

import com.carlink.app.engine.EngineToastFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The log gets an engine's toast in English. A shrunk release APK has gaps in its text ids (removed texts). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class EngineToastLogTest {
    private val first = 0x7f140000
    private val translated = mapOf(0 to "Un", 3 to "Deux", 2500 to "Trois")
    private val english = mapOf(0 to "One", 3 to "Two", 2500 to "Three")
    private fun find(text: String) = EngineToastFilter.english(text, first + 7, { translated[it - first] }, { english[it - first] })

    @Test fun textsBehindGapsAreFound() {
        assertEquals("One", find("Un"))
        assertEquals("Two", find("Deux"))
        assertEquals("Three", find("Trois"))
        assertEquals("Quatre", find("Quatre")) // none of the APK's plain texts
    }

    /** The bound covers every text id of this build; a release has fewer. */
    @Test fun theBoundCoversAllTexts() {
        val resources = RuntimeEnvironment.getApplication().resources
        val base = com.carlink.app.R.string.app_name and 0xFFFF.inv()
        val last = (0xFFFF downTo 0).first { runCatching { resources.getResourceName(base + it) }.isSuccess }
        assertTrue("$last texts", last in 1000 until EngineToastFilter.MOST_TEXTS / 2)
    }
}
