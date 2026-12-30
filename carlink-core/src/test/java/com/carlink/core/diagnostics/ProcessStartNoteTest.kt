package com.carlink.core.diagnostics

import android.app.Application
import android.content.Intent
import com.carlink.core.settings.CarLinkPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class ProcessStartNoteTest {
    @Test fun aStartWithoutAWakeBroadcastOrACrashSaysSo() {
        assertEquals("CarLink started 43 s after the stereo turned on; start with the car on; " +
            "wake broadcast since then: none yet; last crash: none recorded",
            ProcessStartNote.line(43_900, startWithCar = true, wake = null, crash = emptyList()))
    }

    @Test fun aCrashIsNamedWithoutItsMessage() {
        val line = ProcessStartNote.line(90_000, false, Intent.ACTION_BOOT_COMPLETED, wakeAtMillis = 4_000, crash = listOf(
            "crash atEpochMs=1798554000000 thread=main", "java.lang.IllegalStateException: Anna's iPhone", "  at com.carlink.app.X.y(X.kt:1)"))
        assertTrue(line, line.contains("wake broadcast since then: android.intent.action.BOOT_COMPLETED, 86 s ago;"))
        assertTrue(line, line.endsWith(" java.lang.IllegalStateException at com.carlink.app.X.y(X.kt:1)"))
        assertFalse(line, line.contains("Anna"))
    }

    @Test fun aCrashWithoutAStackDoesNotShowItsCausesMessage() {
        val line = ProcessStartNote.line(5_000, false, null, listOf(
            "crash atEpochMs=1798554000000 thread=main", "java.lang.IllegalStateException", "caused by java.io.IOException: Anna's iPhone"))
        assertTrue(line, line.endsWith(" java.lang.IllegalStateException"))
    }

    @Test fun theWakeBroadcastOfThisBootIsRemembered() {
        val app = RuntimeEnvironment.getApplication()
        CarLinkPreferences(app).startOnBoot = false
        EventLog.clear()
        fun logged() = EventLog.entries.value.joinToString("\n") { it.message }
        val before = logged()
        assertFalse(before.contains("since then: com.fyt.boot.ACCON"))
        ProcessStartNote.onWake(app, "com.fyt.boot.ACCON")
        ProcessStartNote.log(app)
        assertTrue(logged().contains("since then: com.fyt.boot.ACCON"))
        android.provider.Settings.Global.putInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 77)
        ProcessStartNote.log(app)
        assertTrue(logged().contains("since then: none yet"))
    }
}
