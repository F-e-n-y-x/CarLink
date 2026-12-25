package com.carlink.core.settings

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.view.KeyEvent
import com.andrerinas.openheadunit.HostIntegration
import com.carlink.core.connection.HeadUnitSignals
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class CoagentUnitTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @After fun reset() {
        HostIntegration.extraKeyActions = emptyList()
        HostIntegration.extraKey = null
        HostIntegration.carSignalKey = "car_mode"
        HostIntegration.carSignalDayValue = 0
        CoagentUnit.mediaKeysHandledElsewhere = { false }
    }

    private fun installMarker() {
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "com.chinatsp.ifly" })
    }

    @Test fun keysMapToStandardCodesAndStatesToPresses() {
        assertEquals(KeyEvent.KEYCODE_MEDIA_PREVIOUS to true, CoagentUnit.parse("PRE", "DOWN"))
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT to false, CoagentUnit.parse("NEXT", "UP"))
        assertEquals(KeyEvent.KEYCODE_VOICE_ASSIST to true, CoagentUnit.parse(" vr ", "down"))
        assertNull("volume stays with the stereo", CoagentUnit.parse("VOLUP", "DOWN"))
        assertNull(CoagentUnit.parse("MUTE", "DOWN"))
        assertNull(CoagentUnit.parse("PRE", "HOLD"))
        assertNull(CoagentUnit.parse(null, null))
    }

    @Test fun showModeIsZeroForNight() {
        assertEquals(true, CoagentUnit.nightFromShowMode("0"))
        assertEquals(false, CoagentUnit.nightFromShowMode(" 1"))
        assertNull(CoagentUnit.nightFromShowMode("2"))
        assertNull(CoagentUnit.nightFromShowMode(null))
    }

    @Test fun otherUnitsGetNothing() {
        assertFalse(CoagentUnit.present(app))
        CoagentUnit.install(app)
        assertTrue(HostIntegration.extraKeyActions.isEmpty())
        assertEquals("car_mode", HostIntegration.carSignalKey)
        android.provider.Settings.System.putInt(app.contentResolver, "show_mode", 0)
        assertNull(HeadUnitSignals.lightsNight(app))
        assertFalse(CoagentUnit.KEY_ACTION in WheelKeyBroadcasts.ACTIONS)
    }

    @Test fun coagentUnitReadsLightsAndKeys() {
        installMarker()
        CoagentUnit.install(app)
        assertEquals("show_mode", HostIntegration.carSignalKey)
        assertEquals(1, HostIntegration.carSignalDayValue)
        android.provider.Settings.System.putInt(app.contentResolver, "show_mode", 0)
        assertEquals(true, HeadUnitSignals.lightsNight(app))
        android.provider.Settings.System.putInt(app.contentResolver, "show_mode", 1)
        assertEquals(false, HeadUnitSignals.lightsNight(app))
        assertTrue(CoagentUnit.KEY_ACTION in WheelKeyBroadcasts.ACTIONS)

        val got = mutableListOf<Pair<Int, Boolean>>()
        val receiver = WheelKeyBroadcasts.receiver { code, down -> got += code to down }
        receiver.onReceive(app, Intent(CoagentUnit.KEY_ACTION).putExtra("Key_code", "NEXT").putExtra("Key_state", "DOWN"))
        receiver.onReceive(app, Intent(CoagentUnit.KEY_ACTION).putExtra("Key_code", "NEXT").putExtra("Key_state", "UP"))
        receiver.onReceive(app, Intent(CoagentUnit.KEY_ACTION).putExtra("Key_code", "VOLUP").putExtra("Key_state", "DOWN"))
        assertEquals(listOf(KeyEvent.KEYCODE_MEDIA_NEXT to true, KeyEvent.KEYCODE_MEDIA_NEXT to false), got)
    }

    @Test fun nextAndPreviousStepAsideWhenTheFceServiceBringsThem() {
        installMarker()
        CoagentUnit.install(app)
        CoagentUnit.mediaKeysHandledElsewhere = { true }
        fun key(code: String) = HostIntegration.extraKey!!(Intent(CoagentUnit.KEY_ACTION).putExtra("Key_code", code).putExtra("Key_state", "DOWN"))
        assertNull(key("NEXT"))
        assertNull(key("PRE"))
        assertEquals("the voice key has no other path", KeyEvent.KEYCODE_VOICE_ASSIST to true, key("VR"))
        CoagentUnit.mediaKeysHandledElsewhere = { false }
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT to true, key("NEXT"))
    }
}
