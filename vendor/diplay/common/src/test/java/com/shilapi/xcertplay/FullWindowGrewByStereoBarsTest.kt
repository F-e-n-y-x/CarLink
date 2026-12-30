package com.shilapi.xcertplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// CarLink: the FYT bar change that tore down a running session (j0hann3sk/CarLink-ZLINK_fix fork).
class FullWindowGrewByStereoBarsTest {
    private val session = CarPlaySessionDisplay(
        width = 768, height = 880, rotation = 0, hideTopBar = false, hideBottomBar = false,
        windowWidth = 768, windowHeight = 880,
    )

    @Test fun theStereosBarsGrowingTheFullWindowKeepTheSession() {
        assertTrue(fullWindowGrewByStereoBars(session, 1012, sharedWindow = false)) // +15 %
        assertTrue(fullWindowGrewByStereoBars(session, 1056, sharedWindow = false)) // +20 %, the limit
    }

    @Test fun muchTallerSharedOrUnchangedWindowsAreNotThisCase() {
        assertFalse("a session started in a camera window", fullWindowGrewByStereoBars(session, 1057, sharedWindow = false))
        assertFalse("split screen and launcher cards follow their own rules", fullWindowGrewByStereoBars(session, 1012, sharedWindow = true))
        assertFalse(fullWindowGrewByStereoBars(session, 880, sharedWindow = false))
    }
}
