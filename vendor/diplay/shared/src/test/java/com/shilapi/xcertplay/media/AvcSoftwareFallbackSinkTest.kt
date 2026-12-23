package com.shilapi.xcertplay.media

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCrypto
import android.media.MediaFormat
import android.view.Surface
import com.shilapi.xcertplay.airplay.VideoCodec
import java.nio.ByteBuffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodec
import org.robolectric.shadows.ShadowMediaCodecList
import org.robolectric.util.ReflectionHelpers

/** CarLink: #175, the sink itself: which decoder each rebuild opens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class AvcSoftwareFallbackSinkTest {
    /** Refuses the format, with the exception MediaCodec also throws for a released surface. */
    private object RefusingCodec : ShadowMediaCodec.CodecConfig.Codec {
        override fun process(input: ByteBuffer, output: ByteBuffer) = Unit
        override fun onConfigured(format: MediaFormat?, surface: Surface?, crypto: MediaCrypto?, flags: Int): Unit =
            throw IllegalArgumentException()
    }

    private object PassThroughCodec : ShadowMediaCodec.CodecConfig.Codec {
        override fun process(input: ByteBuffer, output: ByteBuffer) = Unit
        override fun onConfigured(format: MediaFormat?, surface: Surface?, crypto: MediaCrypto?, flags: Int) = Unit
    }

    private val mime = MediaFormat.MIMETYPE_VIDEO_AVC
    private val software = "OMX.google.h264.decoder"

    @Before fun setUp() {
        forget()
        val capabilities = MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(MediaFormat().apply { setString(MediaFormat.KEY_MIME, mime) })
            .setColorFormats(intArrayOf(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible))
            .setProfileLevels(arrayOf()).build()
        ShadowMediaCodecList.addCodec(MediaCodecInfoBuilder.newBuilder().setName(software)
            .setIsSoftwareOnly(true).setCapabilities(capabilities).build())
        val config = ShadowMediaCodec.CodecConfig(65536, 65536, PassThroughCodec)
        ShadowMediaCodec.addDecoder(mime, config)
        ShadowMediaCodec.addDecoder(software, config)
    }

    @After fun tearDown() {
        ShadowMediaCodec.clearCodecs()
        ShadowMediaCodecList.reset()
        HostVideo.softwareAvc = false
        forget()
    }

    private fun forget() = AvcDecoderFallback.mainScreen.let {
        ReflectionHelpers.setField(it, "hardwareWorked", false)
        ReflectionHelpers.setField(it, "begun", false)
        it.backToHardware()
    }

    private val surface = Surface(SurfaceTexture(0))

    private fun withWorker(rate: Int = 0, label: String? = null, block: (configure: () -> String?, fail: () -> Unit) -> Unit) {
        val sink = AndroidMediaSink(mainVideoFrameRate = rate)
        val worker = AndroidMediaSink::class.java.getDeclaredMethod("newVideoDecoder", Int::class.javaPrimitiveType,
            Surface::class.java, String::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(sink, 110, surface, label, false)
        fun method(name: String, vararg types: Class<*>) = worker.javaClass.getDeclaredMethod(name, *types).apply { isAccessible = true }
        val configure = method("configureDecoder", VideoJob.Config::class.java)
        val fail = method("onJobFailure", String::class.java, Exception::class.java)
        val decoder = worker.javaClass.getDeclaredField("decoder").apply { isAccessible = true }
        try {
            block({
                configure.invoke(worker, VideoJob.Config(VideoCodec.H264, byteArrayOf()))
                val name: String? = (decoder.get(worker) as MediaCodec?)?.name
                name
            }, { fail.invoke(worker, "Frame", IllegalStateException()) })
        } finally {
            method("releaseDecoder").invoke(worker)
            sink.close()
        }
    }

    @Test fun aServiceDeathOnTheFirstFrameOpensTheSoftwareDecoderNext() = withWorker { configure, fail ->
        assertNotEquals(software, configure()) // Robolectric gives a decoder made by type no name
        fail()
        assertEquals(software, configure())
    }

    @Test fun theOperatingRateIsDroppedBeforeHardwareIsGivenUp() = withWorker(rate = 30) { configure, fail ->
        assertNotEquals(software, configure())
        fail()
        assertNotEquals("one try without the rate", software, configure())
        fail()
        assertEquals(software, configure())
    }

    @Test fun aMirrorFollowsTheMainScreen() {
        withWorker(label = " mirror") { configure, fail ->
            assertNotEquals(software, configure())
            repeat(3) { fail(); configure() }
        }
        assertFalse("a mirror's failure says nothing about the main screen", AvcDecoderFallback.mainScreen.active)
        startInSoftware()
        withWorker(label = " mirror") { configure, _ -> assertEquals(software, configure()) }
    }

    @Test fun withoutASoftwareDecoderNothingFallsBack() {
        ShadowMediaCodecList.reset()
        withWorker { configure, fail -> repeat(3) { configure(); fail() } }
        assertFalse(AvcDecoderFallback.mainScreen.active)
    }

    private fun startInSoftware() {
        HostVideo.beginAvc(HostVideo.AvcMemory(softwareRuns = 1, serviceDied = true), 100)
    }

    @Test fun aFallbackFromAnEarlierRunOpensTheSoftwareDecoderAtOnce() {
        startInSoftware()
        withWorker { configure, _ -> assertEquals(software, configure()) }
    }

    @Test fun aFormatTheSoftwareDecoderRefusesGivesHardwareItsTurnBack() {
        ShadowMediaCodec.addDecoder(software, ShadowMediaCodec.CodecConfig(65536, 65536, RefusingCodec))
        startInSoftware()
        withWorker { configure, _ -> repeat(2) { configure() } }
        assertFalse(AvcDecoderFallback.mainScreen.active)
    }

    @Test fun aReleasedSurfaceKeepsTheFallback() {
        ShadowMediaCodec.addDecoder(software, ShadowMediaCodec.CodecConfig(65536, 65536, RefusingCodec))
        startInSoftware()
        surface.release()
        withWorker { configure, _ -> repeat(3) { configure() } }
        assertTrue(AvcDecoderFallback.mainScreen.active)
    }

    @Test fun theSettingIsForTheMainScreenOnly() {
        HostVideo.softwareAvc = true
        withWorker(label = " mirror") { configure, _ -> assertNotEquals(software, configure()) }
    }

    @Test fun theSettingOpensTheSoftwareDecoderAtOnce() {
        HostVideo.softwareAvc = true
        withWorker { configure, _ -> assertEquals(software, configure()) }
    }
}
