package com.carlink.core.connection

import com.carlink.core.connection.WifiDirectCrashGuard.Marker
import com.carlink.core.connection.WifiDirectCrashGuard.RECENT_MILLIS
import com.carlink.core.connection.WifiDirectCrashGuard.STRIKE_WINDOW_MILLIS
import com.carlink.core.connection.WifiDirectCrashGuard.strikesAfter
import com.carlink.core.connection.WifiDirectCrashGuard.systemDied
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiDirectCrashGuardTest {
    // An attempt started 60 s after boot under zygote 575, in boot "a".
    private val marker = Marker(zygotePid = 575, elapsedMillis = 60_000, bootId = "a", bootWallMillis = 1_000_000)
    private fun now(zygote: Int, elapsed: Long, bootId: String? = "a", bootWall: Long = 1_000_000) = Marker(zygote, elapsed, bootId, bootWall)

    @Test fun aNewZygoteSoonAfterInTheSameBootIsTheSystemDying() {
        // The MT8163 unit: system_server died 14 to 45 s into the attempt, CarLink was back soon after.
        assertTrue(systemDied(marker, now(2157, 100_000)))
    }

    @Test fun theSameZygoteIsOnlyCarLinkRestarting() {
        // Swiped away, killed for memory, or reinstalled: zygote stayed.
        assertFalse(systemDied(marker, now(575, 100_000)))
    }

    @Test fun aRealRebootDoesNotCount() {
        // The car switched off and on: a new boot id, even when the new boot is already past the marker's time.
        assertFalse(systemDied(marker, now(400, 90_000, bootId = "b")))
        // Without a boot id, the time since boot going backwards still shows the reboot,
        assertFalse(systemDied(marker.copy(bootId = null), now(400, 30_000, bootId = null)))
        // and so does a boot that began at another wall-clock time.
        assertFalse(systemDied(marker.copy(bootId = null), now(400, 90_000, bootId = null, bootWall = 1_000_000 + 600_000)))
        assertTrue(systemDied(marker.copy(bootId = null), now(400, 90_000, bootId = null, bootWall = 1_000_000 + 2_000)))
    }

    @Test fun aLateRestartDoesNotCount() {
        // Whatever restarted the system long after the attempt began is not tied to Wi-Fi Direct's start.
        assertFalse(systemDied(marker, now(2157, marker.elapsedMillis + RECENT_MILLIS + 1)))
        assertTrue(systemDied(marker, now(2157, marker.elapsedMillis + RECENT_MILLIS)))
    }

    @Test fun unknownPidsNeverCount() {
        assertFalse(systemDied(marker, now(-1, 100_000)))
        assertFalse(systemDied(marker.copy(zygotePid = -1), now(2157, 100_000)))
    }

    @Test fun aMarkerThatDoesNotCountSaysWhy() {
        fun why(n: Marker) = WifiDirectCrashGuard.whyNotCounted(marker, n)
        assertEquals(null, why(now(2157, 100_000)))
        assertEquals("the system kept running (same zygote 575): only CarLink restarted", why(now(575, 100_000)))
        assertEquals("the stereo rebooted (a new boot id)", why(now(400, 90_000, bootId = "b")))
        assertEquals("the stereo rebooted (the time since boot went back)", why(now(400, 30_000)))
        assertEquals("the restart came 600 s after the Wi-Fi Direct attempt started (it counts within 180 s)", why(now(2157, 660_000)))
        assertEquals("the system's process id is unknown", why(now(-1, 100_000)))
    }

    @Test fun homesDialogWaitsForTheBlockUnlessWifiDirectWasChosenByHand() {
        assertFalse(WifiDirectCrashGuard.raisesNotice(blocked = false, chosenByHand = false))
        assertTrue(WifiDirectCrashGuard.raisesNotice(blocked = true, chosenByHand = false))
        assertTrue(WifiDirectCrashGuard.raisesNotice(blocked = false, chosenByHand = true))
    }

    @Test fun strikesOutsideTheWindowAreDropped() {
        val now = 10 * STRIKE_WINDOW_MILLIS
        assertEquals(listOf(now), strikesAfter(listOf(now - STRIKE_WINDOW_MILLIS - 1), now))
        assertEquals(listOf(now - 1_000, now), strikesAfter(listOf(now - 1_000), now))
        // Only the newest STRIKES are kept.
        assertEquals(WifiDirectCrashGuard.STRIKES, strikesAfter(listOf(now - 3_000, now - 2_000, now - 1_000), now).size)
    }
}
