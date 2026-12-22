package com.carlink.core.connection

import com.carlink.core.connection.FytAudioSource.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When CarLink takes FYT's audio source (APPID 10) and gives it back (#126). */
class FytAudioSourceTest {
    private val owed = object : FytAudioSource.Owed { override var value = false }

    @Test fun aSessionThatNeverConnectedNeitherClaimsNorReleases() {
        // #126: com.syu.carlink's port refusal ended the session in milliseconds, yet the radio was switched away.
        val source = FytAudioSource(owed)
        assertEquals(Action.NONE, source.ended())
        assertFalse(owed.value)
    }

    @Test fun aConnectedSessionClaimsOnceAndReleasesAtItsEnd() {
        val source = FytAudioSource(owed)
        assertEquals(Action.CLAIM, source.connected())
        assertTrue("persisted, so a process restart still gives it back", owed.value)
        assertEquals("a reconnect within the session claims nothing more", Action.NONE, source.connected())
        assertEquals(Action.RELEASE, source.ended())
        assertFalse(owed.value)
        assertEquals("released once", Action.NONE, source.ended())
    }

    @Test fun aClaimLeftByAKilledProcessIsReleasedAtTheNextStart() {
        owed.value = true // written by the process that died mid-session
        assertEquals(Action.RELEASE, FytAudioSource(owed).processStarted())
        assertFalse(owed.value)
        assertEquals(Action.NONE, FytAudioSource(owed).processStarted())
    }

    @Test fun claimingSendsTheThirdPartyPlayer() {
        assertEquals(10, FytAudioSource.command(Action.CLAIM, currentAppId = 1))
        assertEquals(10, FytAudioSource.command(Action.CLAIM, currentAppId = null))
    }

    @Test fun releasingRestoresThePreviousSourceOnlyWhileTheSourceIsStillOurs() {
        // ms: cmd 0 [-1] switches back to the previous APPID (p0/a.java a(-1) → a(p0.b.D)).
        assertEquals(-1, FytAudioSource.command(Action.RELEASE, currentAppId = 10))
        // The driver chose the radio during the session, or a call holds it: -1 would switch to the dead 10.
        assertNull(FytAudioSource.command(Action.RELEASE, currentAppId = 1))
        assertNull(FytAudioSource.command(Action.RELEASE, currentAppId = 2))
        assertNull(FytAudioSource.command(Action.RELEASE, currentAppId = 15))
        assertNull("unknown source: send nothing rather than guess", FytAudioSource.command(Action.RELEASE, currentAppId = null))
        assertNull(FytAudioSource.command(Action.NONE, currentAppId = 10))
    }
}
