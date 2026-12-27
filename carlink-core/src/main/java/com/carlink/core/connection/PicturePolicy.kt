package com.carlink.core.connection

/**
 * Android Auto's stream resolutions (DiAuto `Settings.Resolution` ids). [stream] is the size the
 * phone sends in each orientation (DiAuto `HeadUnitScreenConfig.protoForResolution`).
 */
enum class AaResolution(val id: Int, private val landscape: VideoSize, private val portrait: VideoSize, val label: String) {
    P480(1, VideoSize(800, 480), VideoSize(720, 1280), "480p"),
    P720(2, VideoSize(1280, 720), VideoSize(720, 1280), "720p"),
    P1080(3, VideoSize(1920, 1080), VideoSize(1080, 1920), "1080p");

    fun stream(portraitPanel: Boolean): VideoSize = if (portraitPanel) portrait else landscape
}

/**
 * What "Automatic" picture means on this device, for both engines. Null fields leave the engine's
 * own value (the driver's Advanced choice) alone.
 *
 * @property aaResolutionId DiAuto `resolutionId`; 0 keeps DiAuto's own Automatic (sized to the panel).
 * @property aaCodec DiAuto `video-codec`: "H.264" when the device has no hardware HEVC decoder.
 * @property carPlayScalePercent DiPlay `display_scale_percent`: the CarPlay picture is the panel at this size.
 * @property carPlayHevc DiPlay `hevc_enabled`: false when the device has no hardware HEVC decoder,
 *   true when that decoder carries CarPlay's stream ([PicturePolicy.choose]); null leaves DiPlay's own.
 * @property carPlayDirectVideo DiPlay `direct_video_output`: true on slow hardware (a SurfaceView
 *   instead of a TextureView, so no GPU pass per video frame); null leaves the driver's switch alone.
 */
data class PictureChoice(
    val aaResolutionId: Int,
    val aaFps: Int,
    val aaCodec: String?,
    val carPlayScalePercent: Int,
    val carPlayFps: Int,
    val carPlayHevc: Boolean?,
    val summary: String,
    val carPlayDirectVideo: Boolean? = null,
    /** DiAuto `view-mode` SurfaceView on a constrained unit (no GPU pass per frame); null keeps the engine's. */
    val aaSurfaceView: Boolean? = null,
)

/**
 * Automatic picture from the hardware decoder (docs/LOW_END_PERFORMANCE.md, "Picture rules").
 * Automatic never asks for more than it did before this policy existed (Android Auto: DiAuto's
 * own panel-sized resolution at 60 fps; CarPlay: the full panel at 30 fps); it only steps down
 * where the decoder or the device cannot carry that:
 *
 * 1. Codec: H.264 for both engines unless a hardware HEVC decoder exists (DiPlay #13: a wrong HEVC
 *    choice gives a black screen). With hardware HEVC Android Auto keeps its own codec choice;
 *    CarPlay gets HEVC when that decoder carries CarPlay's stream (the size and fps of rule 4) on a
 *    device neither low-end nor constrained, else DiPlay's own. A screen where CarPlay HEVC once
 *    gave no picture stays on H.264 ([CarPlayHevcMemory]).
 * 2. Android Auto resolution: DiAuto's panel class (480p / 720p / 1080p), then down the ladder to
 *    the first size the H.264 decoder carries at 30 fps. A software decoder is held to 720p.
 * 3. Android Auto frame rate: 60 fps only when the decoder carries 60 at that size and the device
 *    is not low-end ([DeviceSignals.lowEnd]); otherwise 30.
 * 4. CarPlay size: the panel at 100 %, 75 % or 50 %, the first the decoder carries at 30 fps
 *    ([carPlayCeiling]; a software decoder no more than 1280×720 pixels; slow hardware no more than
 *    1600×900). Best, Balanced, Light and Custom stay within the same ceiling ([fitCarPlay], #126).
 *    CarPlay frame rate: 60 fps by the Android Auto rule above on hardware that is not slow, else 30. Qualcomm decoders hold
 *    about two frames, so 30 fps cost ~70 ms of lag on a phone used as the screen (2026-11-10).
 * 5. CarPlay video output: on slow hardware ([DeviceSignals.liteRendering]: ≤ 3 GB, weak GPU, slow
 *    CPU, …) DiPlay's Direct video output, a SurfaceView the compositor shows as it is, instead of
 *    a TextureView the app's GPU draws again for every frame (issue #4: lag on a 2 GB stereo).
 */
object PicturePolicy {
    const val AA_AUTOMATIC = 0
    val CARPLAY_SCALES = listOf(100, 75, 50)
    private const val SOFTWARE_MAX_PIXELS = 1280L * 720L
    // ponytail: one pixel cap for every slow unit; keeps 1024x600-1920x720 panels at 100 %, shrinks
    // 1080p and "2K" panels to 75 %. Tune per SoC if reports show a unit that carries more.
    private const val SLOW_HARDWARE_MAX_PIXELS = 1600L * 900L
    /** A constrained unit's CarPlay picture: decoder output buffers and every copy scale with it. */
    private const val CONSTRAINED_MAX_PIXELS = 1280L * 720L

    /** Automatic as it was before this policy: used when nothing is known about the decoder. */
    val ENGINE_DEFAULTS = PictureChoice(AA_AUTOMATIC, 60, null, 100, 30, null, "engine defaults")

    /** Every size [choose] and [turningHighRes] may ask about, so [DeviceCapabilities.read] probes exactly these. */
    fun probeSizes(panel: VideoSize): Set<VideoSize> =
        AaResolution.entries.map { it.stream(panel.portrait) }.toSet() + CARPLAY_SCALES.map { panel.scaled(it) } + AA_1440P

    /** Android Auto's 1440p stream, landscape (a turning screen keeps one landscape stream). */
    val AA_1440P = VideoSize(2560, 1440)

    /**
     * Whether a turning screen (phone, tablet) asks Android Auto for 1440p below a 2560-pixel panel
     * (DiAuto `HostIntegration.turningHighResStream`). Medium and Large show a smaller region of the
     * stream scaled up, so at 1080p they were soft (2.2x on a 2400x1080 phone at Small already).
     * Android Auto sends 1440p only as H.265 (a 1440p H.264 profile gets no picture, DiAuto #35), so
     * it needs a hardware HEVC decoder that carries 2560x1440 at 60 fps; DiAuto still also requires
     * its HEVC reliability list. A panel under 1920 pixels gains little; low-end units never.
     */
    fun turningHighRes(caps: DeviceCapabilities): Boolean {
        val hevc = caps.h265 ?: return false
        return hevc.hardware && hevc.carries(AA_1440P, 60) && !caps.signals.lowEnd && !caps.signals.constrained &&
            maxOf(caps.panel.width, caps.panel.height) >= 1920
    }

    /** The resolution DiAuto's own Automatic picks for this panel below 1440p (`HeadUnitScreenConfig.recalculate`). */
    fun aaPanelClass(panel: VideoSize): AaResolution = if (panel.portrait) {
        if (panel.width > 720 || panel.height > 1280) AaResolution.P1080 else AaResolution.P720
    } else when {
        panel.width <= 800 && panel.height <= 480 -> AaResolution.P480
        panel.width > 1280 || panel.height > 720 -> AaResolution.P1080
        else -> AaResolution.P720
    }

    fun choose(caps: DeviceCapabilities): PictureChoice {
        val hevcOk = caps.hardwareHevc
        val slow = caps.signals.liteRendering
        val codecRule = (if (hevcOk) ENGINE_DEFAULTS else ENGINE_DEFAULTS.copy(aaCodec = H264, carPlayHevc = false))
            .copy(carPlayDirectVideo = if (slow) true else null)
        val avc = caps.h264
        if (avc == null || avc.maxFps.isEmpty()) {
            return codecRule.copy(summary = "no H.264 decoder answered; engine defaults" + directNote(slow) + lowEndNote(caps.signals))
        }
        val fits = { size: VideoSize -> decoderCarries(avc, size) }

        val portrait = caps.panel.portrait
        val panelClass = aaPanelClass(caps.panel)
        // A constrained unit with a 1024x600-class panel decodes 480p: 720p there is mostly scaled away,
        // and 480p is about half the decode work and output buffers (low-end round 5).
        val aaCeiling = if (caps.signals.constrained && caps.panel.pixels <= 1024L * 600L) AaResolution.P480 else panelClass
        val aa = AaResolution.entries.filter { it <= aaCeiling }.reversed().firstOrNull { fits(it.stream(portrait)) }
            ?: AaResolution.P480
        val aaFps = if (avc.hardware && !caps.signals.lowEnd && avc.carries(aa.stream(portrait), 60)) 60 else 30
        // The decoder's ceiling (shared with the Picture presets, #126), then the slow-hardware caps.
        val ceiling = carPlayCeiling(caps) ?: CARPLAY_SCALES.first()
        val scale = CARPLAY_SCALES.filter { it <= ceiling }.firstOrNull { percent ->
            caps.panel.scaled(percent).let {
                fits(it) && (!slow || it.pixels <= SLOW_HARDWARE_MAX_PIXELS) &&
                    (!caps.signals.constrained || it.pixels <= CONSTRAINED_MAX_PIXELS)
            }
        } ?: CARPLAY_SCALES.last()
        val carPlayFps = if (avc.hardware && !slow && !caps.signals.lowEnd && avc.carries(caps.panel.scaled(scale), 60)) 60 else 30

        val hevc = caps.h265
        val carPlayHevc = if (hevc != null && hevc.hardware && hevc.carries(caps.panel.scaled(scale), carPlayFps) &&
            !caps.signals.lowEnd && !caps.signals.constrained) true else codecRule.carPlayHevc
        val codec = if (hevcOk) "engine's choice" else H264
        val carPlayCodec = if (carPlayHevc == true) "HEVC" else codec
        val summary = "Android Auto ${aa.label}${if (aa == panelClass) " (panel)" else ""} $aaFps fps $codec; " +
            "CarPlay $scale% of ${caps.panel} $carPlayFps fps $carPlayCodec${directNote(slow)}; decoder ${avc.name}" +
            (if (avc.hardware) "" else " (software)") + lowEndNote(caps.signals) +
            (if (caps.signals.constrained) "; constrained: CarPlay at most 1280x720, Android Auto SurfaceView" +
                (if (aaCeiling != panelClass) ", 480p" else "") else "")
        return codecRule.copy(
            aaResolutionId = if (aa == panelClass) AA_AUTOMATIC else aa.id,
            aaFps = aaFps,
            carPlayScalePercent = scale,
            carPlayFps = carPlayFps,
            carPlayHevc = carPlayHevc,
            aaSurfaceView = if (caps.signals.constrained) true else null,
            summary = summary,
        )
    }

    /** The H.264 decoder carries [size] at 30 fps (a software one no more than 1280x720 pixels). */
    private fun decoderCarries(avc: DecoderInfo, size: VideoSize) =
        avc.carries(size) && (avc.hardware || size.pixels <= SOFTWARE_MAX_PIXELS)

    /**
     * The largest of [CARPLAY_SCALES] this screen's H.264 decoder carries at 30 fps, as [choose] reads
     * it (its CarPlay size, before the slow-hardware caps), the smallest when none fits; null when no
     * decoder answered the probe. Every Picture choice stays within it (#126).
     */
    fun carPlayCeiling(caps: DeviceCapabilities): Int? {
        val avc = caps.h264?.takeIf { it.maxFps.isNotEmpty() } ?: return null
        return CARPLAY_SCALES.firstOrNull { decoderCarries(avc, caps.panel.scaled(it)) } ?: CARPLAY_SCALES.last()
    }

    /**
     * 60 fps at [size] without the decoder reporting it: a hardware one that carries twice the pixels at
     * 30 fps does the same work per second.
     */
    private fun hasRoomFor60(decoder: DecoderInfo, size: VideoSize) = decoder.hardware && decoder.carries(size) &&
        decoder.maxFps.keys.any { it.pixels >= 2 * size.pixels && decoder.carries(it) }

    /** A Picture preset's CarPlay values after [fitCarPlay]; [note] says what was cut, null when nothing was. */
    data class CarPlayFit(val scalePercent: Int, val fps: Int, val hevc: Boolean?, val note: String?)

    /**
     * A Picture preset (Best, Balanced, Light) asks for [scalePercent] at [fps]; this keeps it within
     * what the decoder carries (#126: Best sent a FYT unit's full 2000x1200 panel, which its decoder
     * could not open, so CarPlay stayed black). The size is cut to [carPlayCeiling] the way Automatic
     * sizes it, then 60 fps drops to 30 where the decoder does not carry 60 at that size ([hasRoomFor60]). The codec:
     * presets leave DiPlay's HEVC switch alone (null) where a hardware HEVC decoder carries the
     * result, since either codec plays it; elsewhere they send H.264 (false), because the switch may
     * still say HEVC from an earlier Automatic start. Without a probe ([caps] null) nothing changes.
     */
    fun fitCarPlay(caps: DeviceCapabilities?, scalePercent: Int, fps: Int): CarPlayFit {
        val avc = caps?.h264?.takeIf { it.maxFps.isNotEmpty() } ?: return CarPlayFit(scalePercent, fps, null, null)
        val ceiling = carPlayCeiling(caps) ?: scalePercent
        val scale = minOf(scalePercent, ceiling)
        val size = caps.panel.scaled(scale)
        val rate = if (fps > 30 && !avc.carries(size, fps) && !hasRoomFor60(avc, size)) 30 else fps
        val hevc = caps.h265
        val hevcCarries = hevc != null && hevc.hardware && (hevc.carries(size, rate) || hasRoomFor60(hevc, size))
        val cut = listOfNotNull(
            "${scale}% of ${caps.panel} instead of ${scalePercent}%".takeIf { scale != scalePercent },
            "$rate fps instead of $fps".takeIf { rate != fps },
            "H.264 (the HEVC decoder does not carry it)".takeIf { !hevcCarries && caps.hardwareHevc },
        )
        val note = if (cut.isEmpty()) null else "CarPlay ${cut.joinToString(", ")}: the most decoder ${avc.name} carries"
        return CarPlayFit(scale, rate, if (hevcCarries) null else false, note)
    }

    /**
     * Custom's stored CarPlay picture against what the decoders *report* (#126 review): no software
     * rule of thumb and no hardware requirement, since a Custom value is the driver's way past a
     * cautious probe. A size counts as carried when the H.264 decoder reports it, or a probed larger
     * one, at 30 fps; else it steps down [CARPLAY_SCALES]. 60 fps drops to 30 where a software
     * decoder does not report it at that size; HEVC goes to H.264 where no HEVC decoder reports the size. Without a probe nothing changes.
     */
    fun fitCustomCarPlay(caps: DeviceCapabilities?, scalePercent: Int, fps: Int, hevc: Boolean): CarPlayFit {
        val avc = caps?.h264?.takeIf { it.maxFps.isNotEmpty() } ?: return CarPlayFit(scalePercent, fps, hevc, null)
        fun reports(decoder: DecoderInfo?, percent: Int, rate: Int) = decoder != null &&
            (listOf(percent) + CARPLAY_SCALES.filter { it >= percent }).any { decoder.carries(caps.panel.scaled(it), rate) }
        val scale = if (reports(avc, scalePercent, 30)) scalePercent
            else CARPLAY_SCALES.filter { it < scalePercent }.firstOrNull { reports(avc, it, 30) } ?: CARPLAY_SCALES.last()
        // A hardware decoder that opens the size gets the rate the driver chose: its reported rate is only a
        // guide (#174: 60 became 30 unasked), and #126 was the size, not the rate.
        val rate = if (fps > 30 && !reports(avc, scale, fps) && !avc.hardware) 30 else fps
        val codec = hevc && (reports(caps.h265, scale, rate) || caps.h265?.hardware == true && reports(caps.h265, scale, 30))
        val cut = listOfNotNull(
            "$scale% instead of $scalePercent%".takeIf { scale != scalePercent },
            "$rate fps instead of $fps".takeIf { rate != fps },
            "H.264 instead of HEVC".takeIf { codec != hevc },
        )
        val note = if (cut.isEmpty()) null else "cut to ${cut.joinToString(", ")}: the most decoder ${avc.name} reports"
        return CarPlayFit(scale, rate, codec, note)
    }

    private fun directNote(slow: Boolean) = if (slow) " direct video output" else ""

    private fun lowEndNote(signals: DeviceSignals) =
        if (signals.liteRendering) "; low-end: ${signals.liteReasons.joinToString()}" else ""

    const val H264 = "H.264"
}
