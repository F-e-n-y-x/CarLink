package com.carlink.core.connection

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Home's "Wi-Fi Direct restarted this stereo" dialog: raised by a restart under Wi-Fi Direct, gone once answered. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class WifiDirectRestartNoticeTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("carlink_wifi_direct_crash", Context.MODE_PRIVATE)

    /** A marker as a Wi-Fi Direct attempt leaves it: zygote 575, 60 s after boot, boot "a". */
    private fun markerUnderOldZygote() = prefs.edit().putInt("marker_zygote", 575)
        .putLong("marker_elapsed", 60_000L).putString("marker_boot_id", "a").putLong("marker_boot_wall", 1_000_000L).commit()

    private fun now(zygote: Int, elapsed: Long = 100_000L, bootId: String = "a") = WifiDirectCrashGuard.Marker(zygote, elapsed, bootId, 1_000_000L)

    /** CarLink back 40 s later under a new zygote, same boot: the system died under the attempt. */
    private fun startAfterSystemRestart() = WifiDirectCrashGuard.checkAfterStart(app, now(2157))

    @Test fun noNoticeWithoutARestart() {
        assertFalse(WifiDirectCrashGuard.noticePending(app))
        markerUnderOldZygote()
        WifiDirectCrashGuard.checkAfterStart(app, now(575)) // same zygote: CarLink restarted, not the system
        assertFalse(WifiDirectCrashGuard.noticePending(app))
    }

    @Test fun oneRestartOnAutomaticDoesNotRaiseIt() {
        markerUnderOldZygote()
        startAfterSystemRestart()
        assertFalse("one restart may be unrelated: no dialog until Wi-Fi Direct is blocked", WifiDirectCrashGuard.noticePending(app))
        assertFalse(WifiDirectCrashGuard.blocks(app))
    }

    @Test fun theSecondRestartBlocksWifiDirectAndRaisesItUntilAnswered() {
        markerUnderOldZygote()
        startAfterSystemRestart()
        markerUnderOldZygote()
        startAfterSystemRestart()
        assertTrue("two restarts in a day block it for Automatic", WifiDirectCrashGuard.blocks(app))
        assertTrue(WifiDirectCrashGuard.noticePending(app))
        assertTrue("Diagnostics says since when", WifiDirectCrashGuard.blockedSince(app)!! > 0L)
        WifiDirectCrashGuard.dismissNotice(app)
        assertFalse(WifiDirectCrashGuard.noticePending(app))
    }

    @Test fun aDriverWhoChoseWifiDirectIsToldAtTheFirstRestartAndAtEachNewOne() {
        markerUnderOldZygote()
        var paused = 0
        WifiDirectCrashGuard.checkAfterStart(app, now(2157), chosenByHand = true) { paused++ }
        assertTrue("nothing else stops the loop for a manual choice", WifiDirectCrashGuard.noticePending(app))
        assertEquals("automatic starts wait, or the next attempt restarts the stereo before the dialog is read", 1, paused)
        assertFalse(WifiDirectCrashGuard.blocks(app))
        WifiDirectCrashGuard.dismissNotice(app)
        markerUnderOldZygote()
        WifiDirectCrashGuard.checkAfterStart(app, now(2157), chosenByHand = true)
        assertTrue(WifiDirectCrashGuard.noticePending(app))
    }

    @Test fun tryAgainLiftsTheBlockAndStartsTheCountAfresh() {
        markerUnderOldZygote(); startAfterSystemRestart()
        markerUnderOldZygote(); startAfterSystemRestart()
        WifiDirectCrashGuard.tryAgain(app)
        assertFalse(WifiDirectCrashGuard.blocks(app))
        assertFalse(WifiDirectCrashGuard.noticePending(app))
        assertEquals(null, WifiDirectCrashGuard.blockedSince(app))
        markerUnderOldZygote(); startAfterSystemRestart()
        assertFalse("one new restart is one strike again", WifiDirectCrashGuard.blocks(app))
    }

    @Test fun aMarkerThatDoesNotCountIsLoggedWithTheReason() {
        com.carlink.core.diagnostics.EventLog.clear()
        markerUnderOldZygote()
        WifiDirectCrashGuard.checkAfterStart(app, now(400, 20_000L, bootId = "b")) // the car was switched off and on
        val line = com.carlink.core.diagnostics.EventLog.entries.value.joinToString("\n") { it.toString() }
        assertTrue(line, line.contains("not counted as a system restart: the stereo rebooted (a new boot id)"))
    }

    /** The MT8163 unit mostly died while the phone was still joining: the attempt's start leaves the marker. */
    @Test fun anAttemptThatNeverConnectedStillCounts() {
        WifiDirectCrashGuard.started(app) // no connected() after it: the system dies while the phone joins
        assertTrue("the start leaves the marker", prefs.contains("marker_elapsed"))
        prefs.edit().putInt("marker_zygote", 575).commit() // the test JVM has no zygote
        val left = WifiDirectCrashGuard.Marker(575, prefs.getLong("marker_elapsed", -1),
            prefs.getString("marker_boot_id", null), prefs.getLong("marker_boot_wall", -1))
        WifiDirectCrashGuard.checkAfterStart(app, left.copy(zygotePid = 2157, elapsedMillis = left.elapsedMillis + 20_000), chosenByHand = true)
        assertTrue(WifiDirectCrashGuard.noticePending(app))
    }

    @Test fun anAttemptThatEndedInThisProcessLeavesNothing() {
        WifiDirectCrashGuard.started(app)
        WifiDirectCrashGuard.ended(app)
        assertFalse(prefs.contains("marker_elapsed"))
        WifiDirectCrashGuard.checkAfterStart(app, now(2157), chosenByHand = true)
        assertFalse(WifiDirectCrashGuard.noticePending(app))
    }

    /** Wi-Fi Direct failed and the next path (hotspot, USB) started without the session going idle. */
    @Test fun theNextPathEndsTheWifiDirectAttempt() {
        WifiDirectCrashGuard.starting(app, com.carlink.core.settings.WirelessPath.WIFI_DIRECT)
        assertTrue(prefs.contains("marker_elapsed"))
        WifiDirectCrashGuard.starting(app, com.carlink.core.settings.WirelessPath.CAR_HOTSPOT)
        assertFalse("a restart during the hotspot attempt is not Wi-Fi Direct's", prefs.contains("marker_elapsed"))
        WifiDirectCrashGuard.checkAfterStart(app, now(2157), chosenByHand = true)
        assertFalse(WifiDirectCrashGuard.noticePending(app))
        assertFalse(prefs.contains("strikes"))
        WifiDirectCrashGuard.starting(app, com.carlink.core.settings.WirelessPath.WIFI_DIRECT)
        WifiDirectCrashGuard.starting(app, null) // USB
        assertFalse(prefs.contains("marker_elapsed"))
    }

    @Test fun automaticStartsArePausedOnlyWhenTheDialogIsRaised() {
        var paused = 0
        markerUnderOldZygote()
        WifiDirectCrashGuard.checkAfterStart(app, now(2157)) { paused++ } // Automatic, first restart: toast only
        assertEquals(0, paused)
        markerUnderOldZygote()
        WifiDirectCrashGuard.checkAfterStart(app, now(2157)) { paused++ } // second: blocked, dialog
        assertEquals(1, paused)
    }
}
