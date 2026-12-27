package com.carlink.core.connection

import com.carlink.core.connection.aa.AaSessionSettings
import com.carlink.core.core.Transport
import com.carlink.core.settings.Picture
import com.carlink.core.settings.UnifiedSettings
import com.carlink.core.settings.VehicleProfile
import com.carlink.core.settings.WirelessPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Capability → Automatic picture rules (docs/LOW_END_PERFORMANCE.md, "Picture rules"). */
class PicturePolicyTest {
    private val strong = DeviceSignals(totalRamMb = 7_600, lowRamDevice = false, cpuCores = 8,
        supportedAbis = listOf("arm64-v8a", "armeabi-v7a"))
    private val weak = DeviceSignals(totalRamMb = 1_900, lowRamDevice = false, cpuCores = 4, supportedAbis = listOf("armeabi-v7a"))

    /** A decoder that carries every probed size up to [maxPixels] at [fps] (and 30 fps up to [maxPixels30]). */
    private fun decoder(panel: VideoSize, maxPixels: Long, fps: Int = 60, maxPixels30: Long = maxPixels, hardware: Boolean = true) =
        DecoderInfo("c2.vendor.avc", hardware, PicturePolicy.probeSizes(panel).mapNotNull { size ->
            when {
                size.pixels <= maxPixels -> size to fps
                size.pixels <= maxPixels30 -> size to 30
                else -> null
            }
        }.toMap())

    private fun caps(panel: VideoSize, h264: DecoderInfo?, hevc: Boolean = false, signals: DeviceSignals = strong) =
        DeviceCapabilities(panel, signals, h264, if (hevc) DecoderInfo("c2.vendor.hevc", true, emptyMap()) else null)

    private val p1080 = 1920L * 1080
    private val p720 = 1280L * 720

    @Test fun aStrongDecoderKeepsTheEngineDefaults() {
        val panel = VideoSize(1920, 1080)
        val choice = PicturePolicy.choose(caps(panel, decoder(panel, p1080 * 2), hevc = true))
        assertEquals(PicturePolicy.AA_AUTOMATIC, choice.aaResolutionId)
        assertEquals(60, choice.aaFps)
        assertNull(choice.aaCodec)
        assertEquals(100, choice.carPlayScalePercent)
        assertEquals(60, choice.carPlayFps) // the decoder carries 60; 30 cost ~70 ms behind a Qualcomm decoder
        assertNull(choice.carPlayHevc)
    }

    @Test fun carPlayGetsHevcWhenTheHardwareDecoderCarriesItsStream() {
        val panel = VideoSize(1920, 1080)
        val avc = decoder(panel, p1080 * 2)
        val hevc = avc.copy(name = "c2.vendor.hevc")
        val choice = PicturePolicy.choose(DeviceCapabilities(panel, strong, avc, hevc))
        assertEquals(60, choice.carPlayFps)
        assertEquals(true, choice.carPlayHevc)
        assertNull("Android Auto keeps its own codec", choice.aaCodec)
        assertTrue(choice.summary, choice.summary.contains("60 fps HEVC"))

        val hevc30 = PicturePolicy.choose(DeviceCapabilities(panel, strong, avc, decoder(panel, p1080 * 2, fps = 30)))
        assertNull("HEVC at 30 fps does not carry a 60 fps CarPlay stream", hevc30.carPlayHevc)
        assertTrue(hevc30.summary, hevc30.summary.contains("engine's choice"))
        val software = PicturePolicy.choose(DeviceCapabilities(panel, strong, avc, hevc.copy(hardware = false)))
        assertEquals(false, software.carPlayHevc)
        val lowEnd = PicturePolicy.choose(DeviceCapabilities(VideoSize(1024, 600), weak,
            decoder(VideoSize(1024, 600), p1080), decoder(VideoSize(1024, 600), p1080)))
        assertNull("low-end keeps DiPlay's own", lowEnd.carPlayHevc)
    }

    @Test fun noHardwareHevcMeansH264ForBothEngines() {
        val panel = VideoSize(1280, 720)
        val choice = PicturePolicy.choose(caps(panel, decoder(panel, p1080), hevc = false))
        assertEquals(PicturePolicy.H264, choice.aaCodec)
        assertEquals(false, choice.carPlayHevc)
    }

    @Test fun aDecoderLimitedTo720pStepsAndroidAutoDownAndShrinksCarPlay() {
        val panel = VideoSize(1920, 720) // wide head unit: Android Auto's panel class is 1080p
        val choice = PicturePolicy.choose(caps(panel, decoder(panel, p720, fps = 30)))
        assertEquals(AaResolution.P720.id, choice.aaResolutionId)
        assertEquals(30, choice.aaFps)
        // 1920x720 (1.38 MP) is too much; 75 % is 1440x540 (0.78 MP) and fits.
        assertEquals(75, choice.carPlayScalePercent)
    }

    @Test fun sixtyFpsOnlyWhereTheDecoderCarriesIt() {
        val panel = VideoSize(1920, 1080)
        val choice = PicturePolicy.choose(caps(panel, decoder(panel, maxPixels = p720, fps = 60, maxPixels30 = p1080)))
        assertEquals(PicturePolicy.AA_AUTOMATIC, choice.aaResolutionId) // 1080p still carried at 30
        assertEquals(30, choice.aaFps)
    }

    @Test fun lowEndHardwareRunsAndroidAutoAt30() {
        val panel = VideoSize(1024, 600)
        val choice = PicturePolicy.choose(caps(panel, decoder(panel, p1080), signals = weak))
        assertEquals(PicturePolicy.AA_AUTOMATIC, choice.aaResolutionId) // 720p is the 1024x600 panel's class
        assertEquals(30, choice.aaFps)
        assertEquals(100, choice.carPlayScalePercent)
        assertTrue(choice.summary, choice.summary.contains("low-end"))
    }

    @Test fun aSoftwareDecoderIsHeldTo720pAnd30Fps() {
        val panel = VideoSize(1920, 1080)
        val choice = PicturePolicy.choose(caps(panel, decoder(panel, p1080 * 2, hardware = false)))
        assertEquals(AaResolution.P720.id, choice.aaResolutionId)
        assertEquals(30, choice.aaFps)
        assertEquals(50, choice.carPlayScalePercent) // 960x540 is the first CarPlay size within 1280x720 pixels
    }

    /** Low-end round 5: a 1 GB, 4-core 1024x600 unit is constrained: AA 480p on SurfaceView, CarPlay capped, 30 fps. */
    @Test fun aOneGigabyteUnitGetsTheConstrainedPicture() {
        val unit = DeviceSignals(totalRamMb = 980, lowRamDevice = false, cpuCores = 4, supportedAbis = listOf("armeabi-v7a"))
        assertTrue(unit.constrained)
        val panel = VideoSize(1024, 600)
        val choice = PicturePolicy.choose(caps(panel, decoder(panel, p1080), signals = unit))
        assertEquals(AaResolution.P480.id, choice.aaResolutionId)
        assertEquals(30, choice.aaFps)
        assertEquals(true, choice.aaSurfaceView)
        assertEquals(100, choice.carPlayScalePercent) // 1024x600 is inside the 1280x720 cap
        assertEquals(30, choice.carPlayFps)
        // A 1920x720 panel on the same unit: CarPlay drops to 75 % (1440x540) under the cap.
        val wide = VideoSize(1920, 720)
        assertEquals(75, PicturePolicy.choose(caps(wide, decoder(wide, p1080), signals = unit)).carPlayScalePercent)
        // 2 GB is not constrained.
        assertFalse(unit.copy(totalRamMb = 1_870).constrained)
    }

    /**
     * Issue #4: a cheap Android 12 stereo, 2 GB, 8 cores at 1.6 GHz, GPU not probed yet, iPhone over
     * USB. CarPlay: the panel at 30 fps in H.264 (as before) and now Direct video output (SurfaceView).
     */
    @Test fun issue4TwoGigabyteStereoGetsTheCheapCarPlayPath() {
        val unit = DeviceSignals(totalRamMb = 1_870, lowRamDevice = false, cpuCores = 8,
            supportedAbis = listOf("arm64-v8a", "armeabi-v7a"), cpuMaxMhz = 1_600)
        val panel = VideoSize(1280, 720)
        val choice = PicturePolicy.choose(caps(panel, decoder(panel, p1080), signals = unit))
        assertEquals(100, choice.carPlayScalePercent)
        assertEquals(30, choice.carPlayFps)
        assertEquals(false, choice.carPlayHevc)
        assertEquals(true, choice.carPlayDirectVideo)
        assertEquals(30, choice.aaFps)
        val cp = CarPlaySettingsPolicy.map(UnifiedSettings(), null, VehicleProfile.GENERIC, true, picture = choice)
        assertEquals(true, cp.directVideoOutput)
        // The same unit with a "2K" panel: 75 % (1500x900) instead of 2.4 MP per frame.
        val big = VideoSize(2000, 1200)
        assertEquals(75, PicturePolicy.choose(caps(big, decoder(big, p1080 * 2), signals = unit)).carPlayScalePercent)
    }

    @Test fun aWeakGpuOrSlowCpuAloneTurnsOnDirectVideo() {
        val panel = VideoSize(1280, 720)
        fun direct(signals: DeviceSignals) = PicturePolicy.choose(caps(panel, decoder(panel, p1080), signals = signals)).carPlayDirectVideo
        assertNull(direct(strong))
        assertEquals(true, direct(strong.copy(gpuRenderer = "PowerVR Rogue GE8322")))
        assertEquals(true, direct(strong.copy(cpuMaxMhz = 1_600)))
        assertEquals(true, PicturePolicy.choose(caps(panel, null, signals = weak)).carPlayDirectVideo) // also without a probe
        // A strong unit keeps a big panel at 100 %.
        val big = VideoSize(2000, 1200)
        assertEquals(100, PicturePolicy.choose(caps(big, decoder(big, p1080 * 2))).carPlayScalePercent)
    }

    @Test fun anUnansweredProbeKeepsTheEngineDefaults() {
        val panel = VideoSize(1024, 600)
        val none = PicturePolicy.choose(caps(panel, null))
        assertEquals(PicturePolicy.AA_AUTOMATIC, none.aaResolutionId)
        assertEquals(60, none.aaFps)
        assertEquals(100, none.carPlayScalePercent)
        val empty = PicturePolicy.choose(caps(panel, DecoderInfo("c2.vendor.avc", true, emptyMap())))
        assertEquals(PicturePolicy.AA_AUTOMATIC, empty.aaResolutionId)
    }

    @Test fun aVeryWeakDecoderFallsToTheBottomOfEachLadder() {
        val panel = VideoSize(1280, 720)
        // Carries 800x480 (384,000 px) and 640x360, nothing larger.
        val choice = PicturePolicy.choose(caps(panel, decoder(panel, maxPixels = 400_000L)))
        assertEquals(AaResolution.P480.id, choice.aaResolutionId)
        assertEquals(50, choice.carPlayScalePercent)
    }

    @Test fun portraitPanelsProbeDiAutosPortraitStreams() {
        val panel = VideoSize(1080, 1920)
        assertEquals(AaResolution.P1080, PicturePolicy.aaPanelClass(panel))
        assertTrue(VideoSize(1080, 1920) in PicturePolicy.probeSizes(panel))
        assertTrue(VideoSize(720, 1280) in PicturePolicy.probeSizes(panel))
        val choice = PicturePolicy.choose(caps(panel, decoder(panel, p720)))
        assertEquals(AaResolution.P720.id, choice.aaResolutionId)
    }

    @Test fun aTurningScreenAsksFor1440pOnlyWhereTheHevcDecoderCarriesIt() {
        val phone = VideoSize(2400, 1080)
        val hevc60 = DecoderInfo("c2.qti.hevc.decoder", true, mapOf(PicturePolicy.AA_1440P to 60))
        assertTrue(PicturePolicy.turningHighRes(DeviceCapabilities(phone, strong, null, hevc60)))
        assertTrue("portrait reads the same", PicturePolicy.turningHighRes(DeviceCapabilities(phone.swapped(), strong, null, hevc60)))
        val hevc30 = hevc60.copy(maxFps = mapOf(PicturePolicy.AA_1440P to 30))
        assertFalse("30 fps at 1440p is not enough", PicturePolicy.turningHighRes(DeviceCapabilities(phone, strong, null, hevc30)))
        assertFalse("software HEVC never", PicturePolicy.turningHighRes(DeviceCapabilities(phone, strong, null, hevc60.copy(hardware = false))))
        assertFalse("no HEVC: Android Auto has no 1440p H.264", PicturePolicy.turningHighRes(DeviceCapabilities(phone, strong, null, null)))
        assertFalse("low-end stays at 1080p", PicturePolicy.turningHighRes(DeviceCapabilities(phone, weak, null, hevc60)))
        assertFalse("a 1280x800 panel gains little", PicturePolicy.turningHighRes(DeviceCapabilities(VideoSize(1280, 800), strong, null, hevc60)))
        assertTrue(PicturePolicy.AA_1440P in PicturePolicy.probeSizes(phone))
    }

    @Test fun panelClassesFollowDiAuto() {
        assertEquals(AaResolution.P480, PicturePolicy.aaPanelClass(VideoSize(800, 480)))
        assertEquals(AaResolution.P720, PicturePolicy.aaPanelClass(VideoSize(1024, 600)))
        assertEquals(AaResolution.P720, PicturePolicy.aaPanelClass(VideoSize(1280, 720)))
        assertEquals(AaResolution.P1080, PicturePolicy.aaPanelClass(VideoSize(1920, 720)))
        assertEquals(AaResolution.P1080, PicturePolicy.aaPanelClass(VideoSize(2944, 1840)))
    }

    @Test fun carPlaySizesRoundLikeDiPlay() {
        assertEquals(VideoSize(1440, 540), VideoSize(1920, 720).scaled(75))
        assertEquals(VideoSize(768, 450), VideoSize(1024, 600).scaled(75))
        assertEquals(VideoSize(512, 300), VideoSize(1024, 600).scaled(50))
    }

    @Test fun lowEndSignals() {
        assertFalse(strong.lowEnd)
        assertTrue(weak.lowEnd)
        assertEquals(listOf("1900 MB RAM", "32-bit only", "4 CPU cores"), weak.lowEndReasons)
        assertTrue(strong.copy(lowRamDevice = true).lowEnd)
        assertTrue(strong.copy(totalRamMb = 2_850).lowEnd) // a "3 GB" head unit
        assertFalse(strong.copy(totalRamMb = 3_700).lowEnd) // a "4 GB" one
        assertFalse(strong.copy(totalRamMb = 0).lowEnd) // unknown memory is not a signal
    }

    // ---- The engines' mappings use the choice only for Automatic ------------------------------

    private val weakChoice = PictureChoice(AaResolution.P720.id, 30, PicturePolicy.H264, 75, 30, false, "test")

    @Test fun androidAutoWritesTheChoiceForAutomaticOnly() {
        fun aa(picture: Picture) = AaSessionSettings.values(UnifiedSettings(picture = picture), Transport.USB, null,
            VehicleProfile.GENERIC, "Car", 160, picture = weakChoice).values
        val auto = aa(Picture.AUTOMATIC)
        assertEquals(2, auto["resolutionId"])
        assertEquals(30, auto["fps-limit"])
        assertEquals("H.264", auto["video-codec"])
        val best = aa(Picture.BEST)
        assertEquals(3, best["resolutionId"])
        assertEquals(60, best["fps-limit"])
        assertFalse(best.containsKey("video-codec"))
        // Without a probe (tests, a failed read), Automatic is what it always was.
        val plain = AaSessionSettings.values(UnifiedSettings(), Transport.USB, null, VehicleProfile.GENERIC, "Car", 160).values
        assertEquals(0, plain["resolutionId"])
        assertEquals(60, plain["fps-limit"])
        assertFalse(plain.containsKey("video-codec"))
    }

    /**
     * Every engine value Automatic picture writes has its Advanced row make Picture Custom, so a driver's edit is
     * not undone at the next start (HEVC off came back on). A new value written here needs its row marked too.
     */
    @Test fun everyValueAutomaticPictureWritesIsARowThatMakesPictureCustom() {
        val full = PictureChoice(AaResolution.P720.id, 30, "H.265", 75, 30, true, "test", carPlayDirectVideo = true, aaSurfaceView = true)
        fun aa(picture: Picture) = AaSessionSettings.values(UnifiedSettings(picture = picture), Transport.USB, null,
            VehicleProfile.GENERIC, "Car", 160, picture = full).values
        val aaRows = mapOf("resolutionId" to "aa_resolution", "fps-limit" to "aa_fps", "video-codec" to "aa_codec", "view-mode" to "aa_view_mode")
        assertEquals(aaRows.keys, aa(Picture.AUTOMATIC).keys - aa(Picture.CUSTOM).keys)
        // CarPlay: every value that differs between Automatic and Custom is one Automatic writes, found by comparing
        // all of CarPlayEngineSettings' fields, so a new one fails here until it is named with its row.
        fun cp(picture: Picture) = CarPlaySettingsPolicy.map(UnifiedSettings(picture = picture), WirelessPath.WIFI_DIRECT,
            VehicleProfile.GENERIC, true, picture = full, appearance = CarLinkAppearance.DARK)
        val cpRows = mapOf("displayScalePercent" to "cp_scale", "fps" to "cp_fps", "hevc" to "cp_hevc", "directVideoOutput" to "cp_direct_output")
        val automatic = cp(Picture.AUTOMATIC)
        val custom = cp(Picture.CUSTOM)
        val written = CarPlayEngineSettings::class.java.declaredFields
            .filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .onEach { it.isAccessible = true }
            .filter { it.get(automatic) != it.get(custom) }.map { it.name }.toSet()
        assertEquals(cpRows.keys, written)
        cpRows.keys.forEach { name -> assertNotNull(name, CarPlayEngineSettings::class.java.getDeclaredField(name).also { it.isAccessible = true }.get(automatic)) }
        (aaRows.values + cpRows.values).forEach { id ->
            assertEquals(id, com.carlink.core.settings.Overrides.PICTURE,
                com.carlink.core.settings.AdvancedSettings.all.first { it.id == id }.overrides)
        }
    }

    // ---- Picture presets are capped at what the decoder carries (#126) -------------------------

    /** #126: FYT UIS7862S, 2000x1200 panel; its decoders carry 75 % (1500x900) but not the full panel. */
    private val fyt = VideoSize(2000, 1200)
    private val fyt75 = fyt.scaled(75).pixels

    private fun preset(picture: Picture, caps: DeviceCapabilities?) = CarPlaySettingsPolicy.map(UnifiedSettings(picture = picture),
        WirelessPath.WIFI_DIRECT, VehicleProfile.GENERIC, true, decoder = caps)

    @Test fun bestOnADecoderThatCannotCarryTheFullPanelIsCapped() {
        val avc = decoder(fyt, fyt75)
        val caps = DeviceCapabilities(fyt, strong, avc, avc.copy(name = "OMX.sprd.hevc.decoder"))
        assertEquals(75, PicturePolicy.carPlayCeiling(caps))
        val best = preset(Picture.BEST, caps)
        assertEquals(75, best.displayScalePercent)
        assertEquals(60, best.fps)
        assertNull("HEVC carries the capped size: the engine's codec is left alone", best.hevc)
        assertTrue(best.pictureNote!!, best.pictureNote!!.contains("75%"))
        val balanced = preset(Picture.BALANCED, caps)
        assertEquals(75, balanced.displayScalePercent)
        assertEquals(30, balanced.fps)
        // Light (75 %) on a decoder that carries only 50 %.
        val small = decoder(fyt, fyt.scaled(50).pixels)
        assertEquals(50, preset(Picture.LIGHT, DeviceCapabilities(fyt, strong, small, null)).displayScalePercent)
        // Custom writes no size and no codec: the driver's own values stay.
        val custom = preset(Picture.CUSTOM, caps)
        assertNull(custom.displayScalePercent)
        assertNull(custom.hevc)
    }

    @Test fun bestOnADecoderThatCarriesTheFullPanelIsUnchanged() {
        val avc = decoder(fyt, fyt.pixels)
        val caps = DeviceCapabilities(fyt, strong, avc, avc.copy(name = "c2.vendor.hevc"))
        assertEquals(100, PicturePolicy.carPlayCeiling(caps))
        val best = preset(Picture.BEST, caps)
        assertEquals(100, best.displayScalePercent)
        assertEquals(60, best.fps)
        assertNull(best.hevc)
        assertNull(best.pictureNote)
        // Without a probe the presets are what they always were.
        val unknown = preset(Picture.BEST, null)
        assertEquals(100, unknown.displayScalePercent)
        assertEquals(60, unknown.fps)
        assertNull(unknown.hevc)
    }

    @Test fun bestStepsDownTo30FpsWhere60IsNotCarried() {
        val avc = decoder(fyt, maxPixels = fyt75, fps = 60, maxPixels30 = fyt.pixels)
        val best = preset(Picture.BEST, DeviceCapabilities(fyt, strong, avc, null))
        assertEquals(100, best.displayScalePercent)
        assertEquals(30, best.fps)
        assertTrue(best.pictureNote!!, best.pictureNote!!.contains("30 fps"))
    }

    @Test fun aHardwareDecoderThatReportsOnly30StillGetsTheChosen60() {
        // #174, and likely #202 (1024x600, decoded in 6-7 ms a frame at 30 fps).
        val panel = VideoSize(1024, 600)
        val avc = decoder(panel, 1_920L * 1_080, fps = 30)
        val caps = DeviceCapabilities(panel, strong, avc, avc.copy(name = "OMX.sprd.hevc.decoder"))
        val best = preset(Picture.BEST, caps)
        assertEquals(60, best.fps)
        assertNull("HEVC has the same room", best.hevc)
        val custom = PicturePolicy.fitCustomCarPlay(caps, 100, 60, hevc = true)
        assertEquals(60, custom.fps)
        assertEquals(true, custom.hevc)
        assertNull(custom.note)
        val software = PicturePolicy.fitCustomCarPlay(caps.copy(h264 = avc.copy(hardware = false)), 100, 60, hevc = false)
        assertEquals("a software decoder is taken at its word", 30, software.fps)
    }

    @Test fun aPresetSendsH264WhenHevcCannotCarryItsSize() {
        // H.264 carries the full panel, HEVC only 75 % (#126's stale HEVC switch from Automatic).
        val avc = decoder(fyt, fyt.pixels)
        val hevc = decoder(fyt, fyt75).copy(name = "OMX.sprd.hevc.decoder")
        val best = preset(Picture.BEST, DeviceCapabilities(fyt, strong, avc, hevc))
        assertEquals(100, best.displayScalePercent)
        assertEquals(60, best.fps)
        assertEquals(false, best.hevc)
        assertTrue(best.pictureNote!!, best.pictureNote!!.contains("H.264"))
    }

    @Test fun carPlayWritesTheChoiceForAutomaticOnly() {
        fun cp(picture: Picture) = CarPlaySettingsPolicy.map(UnifiedSettings(picture = picture), WirelessPath.WIFI_DIRECT,
            VehicleProfile.GENERIC, true, picture = weakChoice)
        val auto = cp(Picture.AUTOMATIC)
        assertEquals(75, auto.displayScalePercent)
        assertEquals(30, auto.fps)
        assertEquals(false, auto.hevc)
        assertEquals(true, CarPlaySettingsPolicy.map(UnifiedSettings(), null, VehicleProfile.GENERIC, true,
            picture = weakChoice.copy(carPlayDirectVideo = true)).directVideoOutput)
        assertNull(auto.directVideoOutput) // null in the choice: the driver's switch is left alone
        assertNull(CarPlaySettingsPolicy.map(UnifiedSettings(picture = Picture.CUSTOM), null, VehicleProfile.GENERIC, true,
            picture = weakChoice.copy(carPlayDirectVideo = true)).directVideoOutput)
        val best = cp(Picture.BEST)
        assertEquals(100, best.displayScalePercent)
        assertEquals(60, best.fps)
        assertNull(best.hevc)
        val plain = CarPlaySettingsPolicy.map(UnifiedSettings(), null, VehicleProfile.GENERIC, true)
        assertEquals(100, plain.displayScalePercent)
        assertEquals(30, plain.fps)
        assertNull(plain.hevc)
    }

    // ---- Custom is capped too, and starts from Automatic's values (#126, wipika's retest) ----------

    private fun custom(stored: StoredCarPlayPicture?, caps: DeviceCapabilities?) = CarPlaySettingsPolicy.map(
        UnifiedSettings(picture = Picture.CUSTOM), WirelessPath.WIFI_DIRECT, VehicleProfile.GENERIC, true,
        decoder = caps, customPicture = stored)

    @Test fun customAboveWhatTheDecoderReportsIsCutForTheSessionOnly() {
        // DiPlay kept 100 % / 30 fps / HEVC from an earlier Balanced; an Advanced edit made it Custom: black.
        val avc = decoder(fyt, fyt75)
        val caps = DeviceCapabilities(fyt, strong, avc, avc.copy(name = "OMX.sprd.hevc.decoder"))
        val cut = custom(StoredCarPlayPicture(100, 30, hevc = true), caps)
        assertNull("nothing is saved: the stored Custom stays the driver's", cut.displayScalePercent)
        assertNull(cut.fps)
        assertNull(cut.hevc)
        assertEquals(75, cut.sessionPicture!!.scalePercent)
        assertNull("30 fps is carried: the stored rate stays", cut.sessionPicture!!.fps)
        assertNull("HEVC carries 75 %: the driver's codec stays", cut.sessionPicture!!.hevc)
        assertTrue(cut.pictureNote!!, cut.pictureNote!!.startsWith("Picture custom: cut to"))
        assertTrue(cut.pictureNote!!, cut.pictureNote!!.contains("75%"))
        // HEVC that cannot carry even the cut size goes to H.264.
        val weakHevc = decoder(fyt, fyt.scaled(50).pixels).copy(name = "OMX.sprd.hevc.decoder")
        val h264 = custom(StoredCarPlayPicture(100, 30, hevc = true), DeviceCapabilities(fyt, strong, avc, weakHevc))
        assertEquals(75, h264.sessionPicture!!.scalePercent)
        assertEquals(false, h264.sessionPicture!!.hevc)
        assertNull(h264.hevc)
        // 60 fps a software decoder does not carry at the stored size drops to 30; a hardware one tries it.
        val hard60 = decoder(fyt, maxPixels = fyt.scaled(50).pixels, fps = 60, maxPixels30 = fyt75)
        assertNull(custom(StoredCarPlayPicture(75, 60, hevc = false), DeviceCapabilities(fyt, strong, hard60, null)).sessionPicture)
        val slow60 = hard60.copy(hardware = false)
        val rate = custom(StoredCarPlayPicture(75, 60, hevc = false), DeviceCapabilities(fyt, strong, slow60, null))
        assertNull(rate.sessionPicture!!.scalePercent)
        assertEquals(30, rate.sessionPicture!!.fps)
        assertNull("H.264 stays H.264", rate.sessionPicture!!.hevc)
        assertNull(rate.fps)
    }

    @Test fun customIsCappedOnlyAtTheReportedLimitNotTheSoftwareRuleOfThumb() {
        // A software H.264 decoder that reports the full panel: Best is held to 1280x720 (50 %), Custom is not.
        val soft = decoder(fyt, fyt.pixels, hardware = false)
        val caps = DeviceCapabilities(fyt, strong, soft, null)
        assertEquals(50, PicturePolicy.carPlayCeiling(caps))
        assertEquals(50, preset(Picture.BEST, caps).displayScalePercent)
        val kept = custom(StoredCarPlayPicture(100, 60, hevc = false), caps)
        assertNull(kept.sessionPicture)
        assertNull(kept.pictureNote)
        // A size between the probed steps counts as carried when a larger probed one is.
        assertNull(custom(StoredCarPlayPicture(90, 30, hevc = false), caps).sessionPicture)
    }

    @Test fun customWithinTheDecoderCeilingIsUntouched() {
        val avc = decoder(fyt, fyt75)
        val caps = DeviceCapabilities(fyt, strong, avc, avc.copy(name = "OMX.sprd.hevc.decoder"))
        val kept = custom(StoredCarPlayPicture(75, 30, hevc = true), caps)
        assertNull(kept.displayScalePercent)
        assertNull(kept.fps)
        assertNull(kept.hevc)
        assertNull(kept.directVideoOutput)
        assertNull(kept.sessionPicture)
        assertNull(kept.pictureNote)
        val smaller = custom(StoredCarPlayPicture(50, 60, hevc = false), caps)
        assertNull(smaller.sessionPicture)
        assertNull(smaller.pictureNote)
    }

    @Test fun customWithoutAProbeIsUntouched() {
        val unknown = custom(StoredCarPlayPicture(100, 60, hevc = true), null)
        assertNull(unknown.displayScalePercent)
        assertNull(unknown.fps)
        assertNull(unknown.hevc)
        assertNull(unknown.sessionPicture)
        assertNull(unknown.pictureNote)
    }

    @Test fun automaticTurnedCustomKeepsAutomaticsValuesForBothEngines() {
        // wipika's unit: Automatic picked 75 % / 30 fps / HEVC for CarPlay, 1080p 30 fps for Android Auto.
        val choice = PicturePolicy.ENGINE_DEFAULTS.copy(aaResolutionId = PicturePolicy.AA_AUTOMATIC, aaFps = 30,
            carPlayScalePercent = 75, carPlayFps = 30, carPlayHevc = true, carPlayDirectVideo = true)
        val seed = CustomPictureSeed.values(choice, hevcFailed = false)
        assertEquals(75, seed.carPlayScalePercent)
        assertEquals(30, seed.carPlayFps)
        assertEquals(true, seed.carPlayHevc)
        assertEquals(true, seed.carPlayDirectVideo)
        assertEquals(mapOf<String, Any>("resolutionId" to 0, "fps-limit" to 30), seed.androidAuto)
        // A screen where CarPlay HEVC gave no picture: Automatic sends H.264, so Custom starts there too.
        assertEquals(false, CustomPictureSeed.values(choice, hevcFailed = true).carPlayHevc)
        // What Automatic leaves to the engines stays the engines' (codec, view mode, direct output).
        val engines = CustomPictureSeed.values(PicturePolicy.ENGINE_DEFAULTS, hevcFailed = false)
        assertNull(engines.carPlayHevc)
        assertNull(engines.carPlayDirectVideo)
        assertEquals(mapOf<String, Any>("resolutionId" to 0, "fps-limit" to 60), engines.androidAuto)
        // A constrained unit: H.264 and SurfaceView for Android Auto, as Automatic writes them each session.
        val constrained = CustomPictureSeed.values(PicturePolicy.ENGINE_DEFAULTS.copy(aaResolutionId = 1, aaFps = 30,
            aaCodec = PicturePolicy.H264, aaSurfaceView = true), hevcFailed = false)
        assertEquals(mapOf<String, Any>("resolutionId" to 1, "fps-limit" to 30, "video-codec" to "H.264", "view-mode" to 0),
            constrained.androidAuto)
    }
}
