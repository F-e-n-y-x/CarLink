package com.carlink.core.settings

import android.app.Application
import android.content.Context
import android.os.Build
import com.shilapi.xcertplay.CarPlayHostIntegration.SessionPicture
import com.shilapi.xcertplay.media.HostVideo
import com.shilapi.xcertplay.media.HostVideo.AvcMemory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import org.robolectric.util.ReflectionHelpers

/** #175: CarPlay in software, remembered for this firmware and app version. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27], application = Application::class)
class CarPlaySoftwareVideoTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private val px3 = AvcMemory(softwareRuns = 1, serviceDied = true, scalePercent = 100)

    @Before @After fun forget() {
        HostVideo.softwareAvc = false
        HostVideo.setAvcMemoryListener(null)
        // The engine's state outlives a test; Robolectric's preferences do not.
        val engine = engine()
        ReflectionHelpers.setField(engine, "hardwareWorked", false)
        ReflectionHelpers.setField(engine, "begun", false)
        HostVideo.retryHardwareAvc()
    }

    private fun engine(): Any = ReflectionHelpers.callInstanceMethod(ReflectionHelpers.getStaticField<Any>(
        Class.forName("com.shilapi.xcertplay.media.AvcDecoderFallback"), "Companion"), "getMainScreen")

    private fun prepare(scale: Int = 100, fps: Int = 60, hevc: Boolean = false, picture: SessionPicture? = null) =
        CarPlaySoftwareVideo.prepare(context, picture, scale, fps) { hevc }

    @Test fun theMemoryLastsUntilTheFirmwareChanges() {
        CarPlaySoftwareVideo.remember(context, px3)
        assertEquals(px3, CarPlaySoftwareVideo.memory(context))
        ShadowBuild.setFingerprint(Build.FINGERPRINT + "-next")
        assertEquals(AvcMemory(), CarPlaySoftwareVideo.memory(context))
    }

    @Test fun anAppUpdateForgetsIt() {
        CarPlaySoftwareVideo.remember(context, AvcMemory(hardwareWorked = true))
        assertTrue(CarPlaySoftwareVideo.memory(context).hardwareWorked)
        shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).lastUpdateTime += 1
        assertFalse(CarPlaySoftwareVideo.memory(context).hardwareWorked)
    }

    @Test fun aRememberedFallbackStartsInSoftwareWithASmallerPicture() {
        CarPlaySoftwareVideo.remember(context, px3)
        assertEquals(SessionPicture(scalePercent = 75, fps = 30), prepare())
        assertTrue(HostVideo.softwareAvcByItself)
    }

    @Test fun withoutAFallbackThePictureIsUntouched() {
        assertNull(prepare())
        assertFalse(HostVideo.softwareAvcByItself)
    }

    @Test fun aDriverWhoChoseSoftwareChoosesThePictureToo() {
        CarPlaySoftwareVideo.remember(context, px3)
        CarPlaySoftwareVideo.save(context, true)
        assertNull(prepare())
        assertTrue(HostVideo.softwareAvc)
    }

    @Test fun anHevcSessionIsNotCut() {
        CarPlaySoftwareVideo.remember(context, px3)
        assertNull(prepare(hevc = true))
    }

    @Test fun anotherSizeTriesTheVideoChipWhenItOnlyRefusedTheOldOne() {
        val refused = px3.copy(serviceDied = false)
        CarPlaySoftwareVideo.remember(context, refused)
        assertEquals("our own cut is not another size", 75, prepare(scale = 100)?.scalePercent)
        assertTrue(CarPlaySoftwareVideo.automatic(context))
        assertNull(prepare(scale = 60, fps = 30))
        assertFalse(HostVideo.softwareAvcByItself)
        assertFalse("and it is forgotten", CarPlaySoftwareVideo.memory(context).software)
    }

    @Test fun switchingOffClearsWhatWasSavedAndWhatRuns() {
        CarPlaySoftwareVideo.remember(context, px3)
        prepare()
        val row = AdvancedSettings.all.first { it.id == "cp_avc_sw" }.control as Control.Toggle
        val access = EngineAccess(context)
        assertEquals("shown as switched on by CarLink", Control.Toggle.AUTOMATIC, row.encoded(access))
        row.write(access, false)
        assertEquals("false", row.encoded(access))
        assertFalse(HostVideo.softwareAvcByItself)
        assertFalse(CarPlaySoftwareVideo.memory(context).software)
        assertNull(prepare())
    }

    @Test fun anUnprovedFallbackIsNotSavedAtTheNextConnection() {
        prepare()
        ReflectionHelpers.setField(engine(), "fellBack", true) // hardware failed, and no software picture followed
        assertEquals("this run stays in software", 75, prepare()?.scalePercent)
        assertEquals(AvcMemory(), CarPlaySoftwareVideo.memory(context))
    }

    @Test fun switchingOffAlsoForgetsAFirstBadRun() {
        CarPlaySoftwareVideo.remember(context, px3.copy(hardwareWorked = true))
        assertFalse("one run does not start in software", CarPlaySoftwareVideo.automatic(context))
        CarPlaySoftwareVideo.save(context, false)
        assertEquals(AvcMemory(hardwareWorked = true), CarPlaySoftwareVideo.memory(context))
    }

    @Test fun theDriversOwnChoiceIsNotShownAsAutomatic() {
        CarPlaySoftwareVideo.save(context, true)
        val row = AdvancedSettings.all.first { it.id == "cp_avc_sw" }.control as Control.Toggle
        assertEquals("true", row.encoded(EngineAccess(context)))
    }

    @Test fun theCutKeepsASmallerPicture() {
        assertEquals(SessionPicture(scalePercent = 75), CarPlaySoftwareVideo.cut(null, 100, 30))
        assertNull("already small", CarPlaySoftwareVideo.cut(null, 50, 30))
        assertEquals("the decoder's own cut stays", SessionPicture(scalePercent = 50, fps = 30, hevc = false),
            CarPlaySoftwareVideo.cut(SessionPicture(scalePercent = 50, hevc = false), 100, 60))
    }
}
