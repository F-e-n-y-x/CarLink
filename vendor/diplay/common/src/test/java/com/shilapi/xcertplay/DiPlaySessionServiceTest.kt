package com.shilapi.xcertplay

import android.content.pm.ServiceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** CarLink: Android 14+ refuses the microphone and location types to a service started just after the app left the screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class DiPlaySessionServiceTest {
    private val device = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
    private val all = device or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
    private val asked = mutableListOf<Int>()

    @Test fun everyTypeIsKeptWhenAndroidAllowsThem() {
        DiPlaySessionService.startWithTypes(all) { asked += it }
        assertEquals(listOf(all), asked)
    }

    @Test fun refusedTypesFallBackToTheConnectedDevice() {
        DiPlaySessionService.startWithTypes(all) { asked += it; if (it != device) throw SecurityException("microphone not eligible") }
        assertEquals(listOf(all, device), asked)
    }

    /** Swallowing this one would only change the crash: Android kills an app whose service never enters the foreground. */
    @Test fun aRefusalOfThePlainTypeIsNotHidden() {
        assertThrows(SecurityException::class.java) {
            DiPlaySessionService.startWithTypes(device) { asked += it; throw SecurityException("no permission") }
        }
        assertEquals(listOf(device), asked)
    }
}
