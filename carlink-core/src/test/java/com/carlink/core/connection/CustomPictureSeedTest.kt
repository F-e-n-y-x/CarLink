package com.carlink.core.connection

import android.app.Application
import com.shilapi.xcertplay.AirPlayPersistence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** #126: an Advanced edit that turns Automatic into Custom first stores Automatic's picture in DiPlay. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class CustomPictureSeedTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun automaticsValuesReplaceDiPlaysStaleOnes() {
        // Stale from an earlier Balanced: the full panel at 60 fps in HEVC, a TextureView.
        AirPlayPersistence.saveDisplayScalePercent(app, 100)
        AirPlayPersistence.saveFps(app, 60)
        AirPlayPersistence.saveHevcEnabled(app, true)
        AirPlayPersistence.saveDirectVideoOutput(app, false)
        val choice = PicturePolicy.ENGINE_DEFAULTS.copy(carPlayScalePercent = 75, carPlayFps = 30, carPlayHevc = false,
            carPlayDirectVideo = true)
        CustomPictureSeed.write(app, CustomPictureSeed.values(choice, hevcFailed = false))
        assertEquals(75, AirPlayPersistence.loadDisplayScalePercent(app))
        assertEquals(30, AirPlayPersistence.loadFps(app))
        assertFalse(AirPlayPersistence.loadHevcEnabled(app))
        assertTrue(AirPlayPersistence.loadDirectVideoOutput(app))
        // The seeded values are what Custom then reads, within the ceiling: nothing more is cut.
        assertEquals(StoredCarPlayPicture(75, 30, hevc = false), CustomPictureSeed.storedCarPlay(app))
    }

    @Test fun whatAutomaticLeavesToDiPlayIsNotWritten() {
        AirPlayPersistence.saveHevcEnabled(app, true)
        AirPlayPersistence.saveDirectVideoOutput(app, false)
        CustomPictureSeed.write(app, CustomPictureSeed.values(PicturePolicy.ENGINE_DEFAULTS, hevcFailed = false))
        assertEquals(100, AirPlayPersistence.loadDisplayScalePercent(app))
        assertEquals(30, AirPlayPersistence.loadFps(app))
        assertTrue("DiPlay's own codec choice stays", AirPlayPersistence.loadHevcEnabled(app))
        assertFalse(AirPlayPersistence.loadDirectVideoOutput(app))
    }
}
