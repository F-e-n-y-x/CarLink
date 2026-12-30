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
        assertEquals(10, sent(source.connected(current = 1))) // radio playing
        // The BT call takes the source (2) and ms's own go-back after it ends returns it to 10:
        // ms's "previous" is now 2, which CarLink never sees. The session ends with the source at 10.
        assertEquals("the radio, not ms's previous (the BT phone)", 1, sent(source.ended(current = 10)))
    }

    /**
     * A call holds the source when the session connects: radio (1) → BT call (2, previous 1) → claim
     * (ms forces 2 while the call runs) → call ends, ms goes back to its previous. Restoring 2 would
     * leave the radio silent; ms's own previous is the right one.
     */
    @Test fun aClaimDuringACallRecordsNothingToRestore() {
        for (call in listOf(2, 15, 16)) { // BT phone, projected call, ms's special source
            source.connected(current = call)
            assertNull("APPID $call", store.restore)
            assertEquals("APPID $call", FytAudioSource.PREVIOUS, sent(source.ended(current = 10)))
        }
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
