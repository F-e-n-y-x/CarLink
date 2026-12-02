package com.carlink.core.perf

import android.content.Context
import android.media.AudioManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import com.carlink.core.connection.DeviceCapabilities

/** One video decoder as the performance work sees it (`PERF hw`). */
data class PerfDecoder(
    val mime: String,
    val name: String,
    /** API 29+ `isHardwareAccelerated && !isSoftwareOnly`; below that, by name. */
    val hardware: Boolean,
    /** API 29+ `isVendor`; null below. */
    val vendor: Boolean?,
    /** API 30+ `FEATURE_LowLatency`; null below (no such flag: vendor keys are the only way). */
    val lowLatency: Boolean?,
)

/**
 * What a device can do, as far as performance gates need to know: experiments are gated on these
 * (never on make or model), and the Diagnostics export carries them as one `PERF caps` block so a
 * field log says which class of unit it came from. Contains no addresses, names or anything
 * personal.
 */
data class PerfDeviceFacts(
    val sdk: Int,
    /** `Build.SOC_MODEL` on API 31+ ("SM6125"), else `Build.HARDWARE` ("qcom"). */
    val soc: String = "",
    val cores: Int = 0,
    val cpuMaxMhz: Int = 0,
    val totalRamMb: Long = 0,
    val lowRam: Boolean = false,
    val refreshHz: Float = 0f,
    /** `AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER`, 0 when unknown. */
    val audioFramesPerBuffer: Int = 0,
    val audioSampleRate: Int = 0,
    val lowLatencyAudio: Boolean = false,
    val proAudio: Boolean = false,
    val gpu: String? = null,
    val decoders: List<PerfDecoder> = emptyList(),
) {
    fun decoder(mime: String): PerfDecoder? = decoders.firstOrNull { it.mime == mime }

    /** Lines for the export header; parsed by scripts/perf/analyze.py. */
    fun format(): String = buildString {
        append("PERF caps api=").append(sdk)
            .append(" soc=").append(token(soc))
            .append(" cores=").append(cores)
            .append(" cpuMaxMhz=").append(cpuMaxMhz)
            .append(" ramMb=").append(totalRamMb)
            .append(" lowRam=").append(lowRam)
            .append(" refreshHz=").append(String.format(java.util.Locale.ROOT, "%.1f", refreshHz))
            .append(" audioFpb=").append(audioFramesPerBuffer)
            .append(" audioRate=").append(audioSampleRate)
            .append(" lowLatencyAudio=").append(lowLatencyAudio)
            .append(" proAudio=").append(proAudio)
            .append(" gpu=").append(token(gpu ?: "unknown"))
        for (d in decoders) {
            append("\nPERF caps decoder mime=").append(d.mime)
                .append(" name=").append(token(d.name))
                .append(" hw=").append(d.hardware)
                .append(" vendor=").append(d.vendor ?: "n/a")
                .append(" lowLatency=").append(d.lowLatency ?: "n/a")
        }
    }

    companion object {
        private fun token(text: String) = text.trim().replace(Regex("\\s+"), "_").ifEmpty { "unknown" }

        private val MIMES = listOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC)

        /** Reads the facts. Scans the codec list (tens of ms on a slow unit): call off the main thread. */
        fun read(context: Context): PerfDeviceFacts {
            val app = context.applicationContext
            val signals = DeviceCapabilities.signals(app)
            val audio = app.getSystemService(AudioManager::class.java)
            val pm = app.packageManager
            return PerfDeviceFacts(
                sdk = Build.VERSION.SDK_INT,
                soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE.orEmpty(),
                cores = signals.cpuCores,
                cpuMaxMhz = signals.cpuMaxMhz,
                totalRamMb = signals.totalRamMb,
                lowRam = signals.lowRamDevice,
                refreshHz = refreshRate(app),
                audioFramesPerBuffer = audio?.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 0,
                audioSampleRate = audio?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 0,
                lowLatencyAudio = runCatching { pm.hasSystemFeature("android.hardware.audio.low_latency") }.getOrDefault(false),
                proAudio = runCatching { pm.hasSystemFeature("android.hardware.audio.pro") }.getOrDefault(false),
                gpu = signals.gpuRenderer,
                decoders = decoders(),
            )
        }

        @Suppress("DEPRECATION") // Display.getRefreshRate works on every API level.
        private fun refreshRate(context: Context): Float = runCatching {
            context.getSystemService(android.hardware.display.DisplayManager::class.java)
                ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate ?: 0f
        }.getOrDefault(0f)

        /** The decoder `createDecoderByType` would pick per MIME type: the first hardware one, else the first. */
        private fun decoders(): List<PerfDecoder> {
            val infos = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.toList() }.getOrDefault(emptyList())
            return MIMES.mapNotNull { mime ->
                val candidates = infos.filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, ignoreCase = true) } }
                val chosen = candidates.firstOrNull { hardware(it) } ?: candidates.firstOrNull() ?: return@mapNotNull null
                PerfDecoder(
                    mime = mime,
                    name = chosen.name,
                    hardware = hardware(chosen),
                    vendor = if (Build.VERSION.SDK_INT >= 29) chosen.isVendor else null,
                    lowLatency = if (Build.VERSION.SDK_INT >= 30) runCatching {
                        chosen.getCapabilitiesForType(mime).isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
                    }.getOrNull() else null,
                )
            }
        }

        /** Same rule as [DeviceCapabilities]; by name below API 29, which has no flags. */
        internal fun hardware(info: MediaCodecInfo): Boolean {
            if (Build.VERSION.SDK_INT >= 29) return info.isHardwareAccelerated && !info.isSoftwareOnly
            return hardwareByName(info.name)
        }

        internal fun hardwareByName(name: String): Boolean {
            val n = name.lowercase(java.util.Locale.ROOT)
            return !(n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.startsWith("omx.ffmpeg.") ||
                n.contains("ffmpeg") || n.contains(".sw.") || n.contains("software"))
        }
    }
}
