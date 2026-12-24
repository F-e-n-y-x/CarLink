package com.andrerinas.openheadunit.location

import android.app.Application
import android.app.Service
import com.andrerinas.openheadunit.HostIntegration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** CarLink: after a crash of ":aa" only CarLink may bring the engine back, not a sticky GPS service on its own. */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
class GpsLocationServiceTest {
    @After fun restore() { HostIntegration.stickyService = true }

    private fun answer() = Robolectric.buildService(GpsLocationService::class.java).create().get().onStartCommand(null, 0, 1)

    @Test fun aHostedEngineIsNotRestartedByItsGpsService() {
        HostIntegration.stickyService = false
        assertEquals(Service.START_NOT_STICKY, answer())
    }

    @Test fun theStandaloneAppKeepsItsStickyService() {
        HostIntegration.stickyService = true
        assertEquals(Service.START_STICKY, answer())
    }
}
