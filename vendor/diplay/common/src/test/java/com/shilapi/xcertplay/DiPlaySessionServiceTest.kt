package com.shilapi.xcertplay

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** CarLink: Android 14+ refuses the microphone type to a service started just after the app left the screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [DiPlaySessionServiceTest.Foreground::class])
class DiPlaySessionServiceTest {
    /** Records the types asked for, and refuses all but the plain one while [refuses]. */
    @Implements(Service::class)
    class Foreground {
        @Implementation fun startForeground(id: Int, notification: Notification, types: Int) {
            asked += types
            if (refuses && types != DEVICE) throw SecurityException("microphone not eligible")
        }
        @Implementation fun stopForeground(remove: Boolean) {}

        companion object {
            val asked = mutableListOf<Int>()
            var refuses = false
        }
    }

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val service: ServiceController<DiPlaySessionService> by lazy { Robolectric.buildService(DiPlaySessionService::class.java).create() }
    private val asked get() = Foreground.asked

    @Before fun setUp() {
        asked.clear()
        Foreground.refuses = false
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        AirPlayPersistence.saveLocationReportingEnabled(app, false)
    }

    @After fun tearDown() {
        service.destroy()
        DiPlaySessionService.stop(app)
    }

    /** What the session start or the screen asked Android for, delivered to the service; null when nothing was. */
    private fun deliver(): Intent? = shadowOf(app).nextStartedService?.also { service.get().onStartCommand(it, 0, 1) }

    private fun start() { DiPlaySessionService.start(app); deliver() }

    @Test fun everyTypeIsAskedForOnceWhenAndroidAllowsThem() {
        start()
        assertEquals(listOf(ALL), asked)
        DiPlaySessionService.onScreenShown(app)
        assertNull("nothing is missing", deliver())
    }

    @Test fun aRefusedMicrophoneDoesNotStopTheSession() {
        Foreground.refuses = true
        start()
        assertEquals(listOf(ALL, DEVICE), asked)
    }

    @Test fun theMicrophoneIsAskedForAgainWhenTheScreenComesBack() {
        Foreground.refuses = true
        start()
        asked.clear()
        Foreground.refuses = false
        DiPlaySessionService.onScreenShown(app)
        deliver()
        assertEquals(listOf(ALL), asked)
        DiPlaySessionService.onScreenShown(app)
        assertNull("and then not again", deliver())
    }

    /** A second start from the background must not take the microphone from a running call. */
    @Test fun typesAlreadyGrantedAreNeverReduced() {
        start()
        asked.clear()
        Foreground.refuses = true
        start()
        assertEquals("no call with fewer types", listOf(ALL), asked)
        DiPlaySessionService.onScreenShown(app)
        assertNull("they are still held", deliver())
    }

    @Test fun carPlaysOwnScreenAsksWhenItIsInFront() {
        Foreground.refuses = true
        start()
        val screen = Robolectric.buildActivity(CarPlayHostActivity::class.java).setup()
        val asks = generateSequence { shadowOf(app).nextStartedService }.count { it.component?.className == DiPlaySessionService::class.java.name }
        screen.pause().stop().destroy()
        assertEquals(1, asks)
    }

    @Test fun noSessionMeansNothingToAskFor() {
        Foreground.refuses = true
        start()
        DiPlaySessionService.stop(app)
        service.destroy()
        DiPlaySessionService.onScreenShown(app)
        assertNull(deliver())
    }

    /** Hiding this one would only change the crash: Android kills an app whose service never enters the foreground. */
    @Test fun aRefusalOfThePlainTypeIsNotHidden() {
        assertThrows(SecurityException::class.java) { DiPlaySessionService.startWithTypes(DEVICE, 0) { throw SecurityException("no permission") } }
    }

    private companion object {
        const val DEVICE = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        const val ALL = DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
    }
}
