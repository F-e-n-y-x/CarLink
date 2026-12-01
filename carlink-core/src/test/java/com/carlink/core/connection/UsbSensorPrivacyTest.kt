package com.carlink.core.connection

import org.junit.Assert.assertEquals
import org.junit.Test

class UsbSensorPrivacyTest {
    private val android = 0x18D1
    private val apple = 0x05AC

    @Test fun anIphoneIsAudioCapableEvenWithoutAnAudioInterfaceListed() {
        assertEquals(UsbSensorPrivacy.Capture(audio = true, video = false), UsbSensorPrivacy.capture(apple, listOf(0xFF)))
    }

    @Test fun audioAndVideoClassesAreFoundOnAnyDevice() {
        assertEquals(UsbSensorPrivacy.Capture(audio = true, video = false), UsbSensorPrivacy.capture(android, listOf(0xFF, 1)))
        assertEquals(UsbSensorPrivacy.Capture(audio = false, video = true), UsbSensorPrivacy.capture(android, listOf(14)))
        assertEquals(UsbSensorPrivacy.Capture(audio = false, video = false), UsbSensorPrivacy.capture(android, listOf(0xFF)))
    }

    @Test fun blockedOnlyWhenTheSwitchIsOnAndTheDeviceCaptures() {
        val audio = UsbSensorPrivacy.Capture(audio = true, video = false)
        assertEquals(listOf(Problem.MIC_PRIVACY), UsbSensorPrivacy.problems(audio, micBlocked = true, cameraBlocked = false))
        assertEquals(emptyList<Problem>(), UsbSensorPrivacy.problems(audio, micBlocked = false, cameraBlocked = true))
        val plain = UsbSensorPrivacy.Capture(audio = false, video = false)
        assertEquals(emptyList<Problem>(), UsbSensorPrivacy.problems(plain, micBlocked = true, cameraBlocked = true))
        val both = UsbSensorPrivacy.Capture(audio = true, video = true)
        assertEquals(listOf(Problem.MIC_PRIVACY, Problem.CAMERA_PRIVACY), UsbSensorPrivacy.problems(both, micBlocked = true, cameraBlocked = true))
    }
}
