package com.andrerinas.openheadunit.decoder

import android.app.Application
import android.content.Context
import android.graphics.SurfaceTexture
import android.view.Surface
import com.andrerinas.openheadunit.utils.Settings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

/**
 * CarLink: AapProjectionActivity.onDestroy hands its surface back through
 * [VideoDecoder.stopAndDetachIfCurrentSurface], because a TextureView releases its surface only
 * after onDestroy, when the activity's view callback is already gone. The stop must be skipped
 * when a relaunched instance already gave the decoder a newer surface, and when it does stop it
 * must detach the surface too, so a late frame cannot rebuild the codec on it.
 */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
class VideoDecoderSurfaceDetachTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private lateinit var decoder: VideoDecoder

    @Before fun setUp() {
        context.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        decoder = VideoDecoder(Settings(context))
    }

    private fun newSurface() = Surface(SurfaceTexture(0))

    @Test
    fun `the current surface is stopped and detached`() {
        val surface = newSurface()
        decoder.setSurface(surface)

        assertTrue(decoder.stopAndDetachIfCurrentSurface(surface))

        assertFalse(decoder.isCurrentSurface(surface))
        assertFalse(decoder.hasValidSurface())
    }

    @Test
    fun `a stale surface neither stops nor detaches the newer one`() {
        val old = newSurface()
        val newer = newSurface()
        decoder.setSurface(old)
        decoder.setSurface(newer)

        assertFalse(decoder.stopAndDetachIfCurrentSurface(old))

        assertTrue(decoder.isCurrentSurface(newer))
    }

    @Test
    fun `the plain compare-and-stop keeps the surface attached`() {
        val surface = newSurface()
        decoder.setSurface(surface)

        assertTrue(decoder.stopIfCurrentSurface(surface, DecoderStopPolicy.REASON_SURFACE_DESTROYED))

        assertTrue(decoder.isCurrentSurface(surface))
    }
}
