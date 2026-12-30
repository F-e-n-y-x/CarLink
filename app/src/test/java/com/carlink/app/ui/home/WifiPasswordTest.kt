package com.carlink.app.ui.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When Home's Wi-Fi dialog lets the driver save. */
class WifiPasswordTest {
    @Test fun aPasswordOfTheRightLengthSaves() {
        assertTrue(canSaveWifi(hotspot = false, "Home", "12345678"))
        assertTrue(canSaveWifi(hotspot = true, "Car", "12345678"))
        assertFalse("too short", canSaveWifi(hotspot = false, "Home", "1234567"))
        assertFalse("too long", canSaveWifi(hotspot = false, "Home", "1".repeat(64)))
    }

    @Test fun anOpenWifiSavesWithoutAPasswordButTheHotspotNeedsOne() {
        assertTrue(canSaveWifi(hotspot = false, "Open", ""))
        assertFalse(canSaveWifi(hotspot = true, "Car", ""))
    }

    /** Above a keyboard an 800x480 or 1024x600 stereo has room for the field and the buttons only. */
    @Test fun onALowScreenTheWordsMakeRoomWhileTyping() {
        listOf(480, 600, 411).forEach { assertTrue("$it", typingHidesWords(typing = true, it)) }
        assertFalse("not typing: everything is read first", typingHidesWords(typing = false, 480))
        assertFalse("phone portrait", typingHidesWords(typing = true, 891))
    }

    @Test fun aNameIsAlwaysNeeded() {
        assertFalse(canSaveWifi(hotspot = false, "", "12345678"))
        assertFalse(canSaveWifi(hotspot = false, "  ", "12345678"))
    }
}
