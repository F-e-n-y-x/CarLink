package com.shilapi.xcertplay.network

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** CarLink: Android 11+ starts the car's hotspot through its tethering service. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TetheringManagerStartTest {
    private val answers = mutableListOf<Int>()
    private val log = mutableListOf<String>()

    private fun start(call: ((Int) -> Unit) -> Unit) = TetheringManagerStart.start(call, waitMillis = 50, answers::add, log::add)

    @Test fun aStartedHotspotIsReported() {
        start { answer -> answer(0) }
        assertEquals(listOf(0), answers)
    }

    /** A refusal for want of access leaves the way open for the shell's start, as before. */
    @Test fun missingAccessIsASecurityError() {
        assertThrows(SecurityException::class.java) { start { answer -> answer(14) } }
        assertTrue(answers.isEmpty())
    }

    /** Before, a refused start on Android 11+ always went on to the shell's (ADB); cars that rely on it keep it. */
    @Test fun anyOtherRefusalStillGoesToTheShell() {
        var on = false
        val result = CarHotspotTethering.enable(1_000, { false }, { true }, { on }, startFallback = { on = true; true }) {
            start { answer -> answer(5) }
        }
        assertEquals(CarHotspotTethering.Result.READY, result)
        assertTrue(answers.isEmpty())
        assertTrue(log.single().contains("5"))
    }

    @Test fun anErrorInsideAndroidStillGoesToTheShell() {
        var on = false
        val result = CarHotspotTethering.enable(1_000, { false }, { true }, { on }, startFallback = { on = true; true }) {
            TetheringManagerStart.refusalsOf { throw java.lang.reflect.InvocationTargetException(IllegalStateException("no")) }
        }
        assertEquals(CarHotspotTethering.Result.READY, result)
        assertThrows(SecurityException::class.java) {
            TetheringManagerStart.refusalsOf { throw java.lang.reflect.InvocationTargetException(SecurityException("no")) }
        }
    }

    /** Android 11+ takes this way; without a tethering service it says so instead of trying the older call. */
    @Test fun android11AndNewerStartThroughTetheringManager() {
        val context = object : android.content.ContextWrapper(org.robolectric.RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext() = this
            override fun getSystemService(name: String): Any? = null
        }
        val error = assertThrows(NoSuchMethodException::class.java) {
            PlatformTetheringStart.start(context, android.os.ResultReceiver(null), log::add)
        }
        assertEquals("no tethering service", error.message)
    }

    @Test fun aCancelledStartKeepsItsInterruption() {
        Thread.currentThread().interrupt()
        start { }
        assertTrue(Thread.interrupted())
        assertTrue(answers.isEmpty())
    }

    /** The hotspot's own state decides then ([CarHotspotTethering]). */
    @Test fun noAnswerInTimeIsLeftToTheHotspotsState() {
        start { }
        assertTrue(answers.isEmpty())
    }

    @Test fun theCallExistsOnAndroid13() {
        assertNotNull(TetheringManagerStart.Api.find())
    }
}
