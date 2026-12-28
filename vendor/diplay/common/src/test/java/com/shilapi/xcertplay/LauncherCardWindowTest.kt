package com.shilapi.xcertplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CarLink (#244). */
class LauncherCardWindowTest {
    @Test fun aCardIsClearlySmallerBothWays() {
        assertTrue(LauncherCardWindow.isCard(825, 488, 1280, 720))
        assertFalse("full screen", LauncherCardWindow.isCard(1280, 720, 1280, 720))
        assertFalse("bars", LauncherCardWindow.isCard(1200, 640, 1280, 720))
        assertFalse("a camera strip or half a screen", LauncherCardWindow.isCard(640, 720, 1280, 720))
        assertFalse(LauncherCardWindow.isCard(1280, 400, 1280, 720))
        assertFalse("unknown", LauncherCardWindow.isCard(0, 0, 1280, 720))
        assertFalse(LauncherCardWindow.isCard(825, 488, 0, 0))
    }

    @Test fun onlyAWindowThatFillsTheScreenIsRememberedAsFull() {
        assertTrue(LauncherCardWindow.isFull(1280, 720, 1280, 720))
        assertTrue("bars", LauncherCardWindow.isFull(1200, 640, 1280, 720))
        assertTrue("both bars on a small screen", LauncherCardWindow.isFull(1024, 492, 1024, 600))
        assertFalse("a camera strip", LauncherCardWindow.isFull(800, 720, 1280, 720))
        assertFalse(LauncherCardWindow.isFull(825, 488, 1280, 720))
    }
}
