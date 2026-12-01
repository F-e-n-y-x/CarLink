package com.carlink.core.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerfDeviceFactsTest {
    @Test fun formatsOneParsableBlock() {
        val facts = PerfDeviceFacts(
            sdk = 29, soc = "qcom", cores = 8, cpuMaxMhz = 2000, totalRamMb = 5600, refreshHz = 60f,
            audioFramesPerBuffer = 240, audioSampleRate = 48000, lowLatencyAudio = true, gpu = "Adreno (TM) 610",
            decoders = listOf(PerfDecoder("video/avc", "c2.qti.avc.decoder", hardware = true, vendor = true, lowLatency = null)),
        )
        assertEquals(
            "PERF caps api=29 soc=qcom cores=8 cpuMaxMhz=2000 ramMb=5600 lowRam=false refreshHz=60.0 audioFpb=240 " +
                "audioRate=48000 lowLatencyAudio=true proAudio=false gpu=Adreno_(TM)_610\n" +
                "PERF caps decoder mime=video/avc name=c2.qti.avc.decoder hw=true vendor=true lowLatency=n/a",
            facts.format(),
        )
    }

    @Test fun softwareDecodersByName() {
        assertFalse(PerfDeviceFacts.hardwareByName("OMX.google.h264.decoder"))
        assertFalse(PerfDeviceFacts.hardwareByName("c2.android.hevc.decoder"))
        assertFalse(PerfDeviceFacts.hardwareByName("OMX.ffmpeg.hevc.decoder"))
        assertTrue(PerfDeviceFacts.hardwareByName("OMX.qcom.video.decoder.avc"))
        assertTrue(PerfDeviceFacts.hardwareByName("OMX.MTK.VIDEO.DECODER.AVC"))
    }
}
