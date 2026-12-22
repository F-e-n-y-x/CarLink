package com.carlink.core.connection

import com.carlink.core.connection.FytAudioSource.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When CarLink takes FYT's audio source (APPID 10) and gives it back, and to what (#126). */
class FytAudioSourceTest {
    private val store = object : FytAudioSource.Store {
        override var owed = false
        override var restore: Int? = null
    }
    private val source = FytAudioSource(store)

    private fun sent(step: Step) = (step as Step.Send).value

    @Test fun aSessionThatNeverConnectedNeitherClaimsNorReleases() {
        // #126: com.syu.carlink's port refusal ended the session in milliseconds, yet the radio was switched away.
        assertEquals(Step.None, source.ended(current = 1))
        assertFalse(store.owed)
    }

    @Test fun aConnectedSessionClaimsOnceAndGivesTheRadioBackAtItsEnd() {
        assertEquals(10, sent(source.connected(current = 1)))
        assertTrue("persisted, so a process restart still gives it back", store.owed)
        assertEquals(1, store.restore)
        assertEquals("a reconnect within the session claims nothing more", Step.None, source.connected(current = 10))
        assertEquals("the radio itself, not -1", 1, sent(source.ended(current = 10)))
        assertFalse(store.owed)
        assertNull(store.restore)
        assertEquals("released once", Step.None, source.ended(current = 10))
    }

    /**
     * ms moves its "previous" only when the source changes (p0/d.java:3754-3757): radio → CarPlay (10,
     * previous 1) → BT call (2, previous 10) → call ends, ms's -1 (10, previous 2). A -1 now went to the
     * BT phone; the source recorded at the claim is the radio.
     */
    @Test fun aCallDuringTheSessionStillRestoresTheSourceFromBeforeTheClaim() {
        source.connected(current = 1)
        assertEquals(1, sent(source.ended(current = 10)))
    }

    @Test fun withNoSourceRecordedTheReleaseFallsBackToThePreviousOne() {
        source.connected(current = 10) // ms had already switched to 10 itself: its own previous is the right one
        assertNull(store.restore)
        assertEquals(FytAudioSource.PREVIOUS, sent(source.ended(current = 10)))
        source.connected(current = null) // sys.app_id unreadable
        assertEquals(FytAudioSource.PREVIOUS, sent(source.ended(current = 10)))
    }

    @Test fun nothingIsSentWhileTheSourceIsNoLongerOurs() {
        // The driver chose the radio during the session, or a call holds it, or it cannot be read.
        for (current in listOf(1, 2, 15, null)) {
            source.connected(current = 3)
            assertTrue("current $current", source.ended(current = current) is Step.Skip)
            assertFalse("not owed any more", store.owed)
        }
    }

    @Test fun aClaimLeftByAKilledProcessIsReleasedLater() {
        store.owed = true // written by the process that died mid-session
        store.restore = 1
        assertEquals(1, sent(FytAudioSource(store).ended(current = 10)))
        assertEquals(Step.None, FytAudioSource(store).ended(current = 10))
    }
}
