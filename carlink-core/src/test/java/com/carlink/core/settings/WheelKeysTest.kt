package com.carlink.core.settings

import android.view.KeyEvent
import com.carlink.core.connection.CarPlaySettingsPolicy
import com.carlink.core.connection.aa.AaSessionSettings
import com.carlink.core.core.Transport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WheelKeysTest {
    @Test fun oneKeyPerActionAndOneActionPerKey() {
        var keys = WheelKeys.assign(emptyMap(), WheelAction.VOICE, 84)
        keys = WheelKeys.assign(keys, WheelAction.VOICE, 300)
        assertEquals(mapOf(WheelAction.VOICE to 300), keys)
        // Learning the same button for another action moves it.
        keys = WheelKeys.assign(keys, WheelAction.ANSWER, 300)
        assertEquals(mapOf(WheelAction.ANSWER to 300), keys)
    }

    @Test fun backVolumeHomeAndPowerCannotBeLearnt() {
        for (code in listOf(KeyEvent.KEYCODE_UNKNOWN, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_POWER,
                KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE, -1)) {
            assertFalse("$code", WheelKeys.canLearn(code))
        }
        for (code in listOf(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_DPAD_CENTER, 312, 3001)) {
            assertTrue("$code", WheelKeys.canLearn(code))
        }
    }

    @Test fun navigationActionsReachBothEngines() {
        val keys = mapOf(WheelAction.LEFT to 700, WheelAction.RIGHT to KeyEvent.KEYCODE_DPAD_RIGHT, WheelAction.SELECT to 701,
            WheelAction.HOME to 702, WheelAction.BACK to KeyEvent.KEYCODE_BACK, WheelAction.NEXT to 88)
        // Android Auto: a knob turn is its rotary step (SOFT_LEFT/RIGHT, also from a D-pad key); Back is listed even as "4-4".
        assertEquals(setOf("1-700", "2-22", "23-701", "3-702", "4-4", "87-88"), WheelKeys.diAutoKeyCodes(keys))
        // CarPlay: D-pad keys turn the knob wheel; the physical codes of the navigation actions reach the knob on a touchscreen.
        assertEquals(mapOf(700 to KeyEvent.KEYCODE_DPAD_LEFT, 701 to KeyEvent.KEYCODE_DPAD_CENTER, 702 to KeyEvent.KEYCODE_HOME,
            88 to KeyEvent.KEYCODE_MEDIA_NEXT), WheelKeys.remap(keys))
        assertEquals(setOf(700, KeyEvent.KEYCODE_DPAD_RIGHT, 701, 702, KeyEvent.KEYCODE_BACK), WheelKeys.carPlayKnobKeys(keys))
        assertFalse(WheelKeys.needsCarPlayCallKeys(keys))
    }

    @Test fun backIsLearnableForTheBackActionOnly() {
        assertTrue(WheelKeys.canLearn(WheelAction.BACK, KeyEvent.KEYCODE_BACK))
        assertFalse(WheelKeys.canLearn(WheelAction.VOICE, KeyEvent.KEYCODE_BACK))
        assertFalse(WheelKeys.canLearn(WheelAction.BACK, KeyEvent.KEYCODE_HOME))
        assertEquals(mapOf(WheelAction.BACK to KeyEvent.KEYCODE_BACK), WheelKeys.decode("BACK=4,VOICE=4"))
        // A learned Back button owns DiAuto's Back entry: "Back to the phone" adds no second one.
        val aa = AaSessionSettings.values(UnifiedSettings(wheelKeys = mapOf(WheelAction.BACK to 312)), Transport.USB, null,
            VehicleProfile.GENERIC, "Car", 160).values
        assertEquals(setOf("4-312"), aa["key-codes"])
    }

    @Test fun translatesToTheStandardKeysBothEnginesHandle() {
        val keys = mapOf(WheelAction.VOICE to 84, WheelAction.ANSWER to 600, WheelAction.HANG_UP to 601,
            WheelAction.PLAY_PAUSE to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, WheelAction.NEXT to 88, WheelAction.PREVIOUS to 87)
        val remap = mapOf(84 to KeyEvent.KEYCODE_VOICE_ASSIST, 600 to KeyEvent.KEYCODE_CALL, 601 to KeyEvent.KEYCODE_ENDCALL,
            88 to KeyEvent.KEYCODE_MEDIA_NEXT, 87 to KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        // Play/pause already is the play/pause key: nothing to translate.
        assertEquals(remap, WheelKeys.remap(keys))
        // DiAuto's keymap is "logical-physical".
        assertEquals(setOf("231-84", "5-600", "6-601", "87-88", "88-87"), WheelKeys.diAutoKeyCodes(keys))
        assertTrue(WheelKeys.needsCarPlayCallKeys(keys))
        assertFalse(WheelKeys.needsCarPlayCallKeys(mapOf(WheelAction.NEXT to 88)))
    }

    @Test fun encodeDecodeRoundTripsAndDropsJunk() {
        val keys = mapOf(WheelAction.VOICE to 84, WheelAction.PREVIOUS to 3002)
        assertEquals(keys, WheelKeys.decode(WheelKeys.encode(keys)))
        assertEquals(emptyMap<WheelAction, Int>(), WheelKeys.decode(null))
        assertEquals(emptyMap<WheelAction, Int>(), WheelKeys.decode(""))
        assertEquals(mapOf(WheelAction.NEXT to 87), WheelKeys.decode("NEXT=87,ZOOM=5,VOICE=x,ANSWER=4,junk"))
    }

    @Test fun bothEnginesReceiveTheMapping() {
        val settings = UnifiedSettings(wheelKeys = mapOf(WheelAction.VOICE to 84, WheelAction.HANG_UP to 601))
        val aa = AaSessionSettings.values(settings, Transport.USB, null, VehicleProfile.GENERIC, "Car", 160).values
        assertEquals(setOf("231-84", "6-601", "4-4"), aa["key-codes"])
        // Nothing learnt and Back left to the menu (#72): DiAuto's keymap is cleared, not left from an earlier session.
        assertEquals(emptySet<String>(), AaSessionSettings.values(UnifiedSettings(androidAutoBack = false), Transport.USB, null,
            VehicleProfile.GENERIC, "Car", 160).values["key-codes"])

        val cp = CarPlaySettingsPolicy.map(settings, null, VehicleProfile.GENERIC, true)
        assertEquals(mapOf(84 to KeyEvent.KEYCODE_VOICE_ASSIST, 601 to KeyEvent.KEYCODE_ENDCALL), cp.wheelKeyRemap)
        assertTrue(cp.callKeys)
        assertFalse(CarPlaySettingsPolicy.map(UnifiedSettings(), null, VehicleProfile.GENERIC, true).callKeys)
    }

    @Test fun carLinkControlsNeverReachThePhone() {
        val keys = mapOf(WheelAction.CARLINK to 300, WheelAction.UP to 19, WheelAction.LEFT to 401)
        assertFalse(WheelAction.CARLINK.isNavigation)
        assertEquals(setOf(19, 401), WheelKeys.carPlayKnobKeys(keys))
        assertEquals(mapOf(401 to KeyEvent.KEYCODE_DPAD_LEFT), WheelKeys.remap(keys))
        assertEquals(setOf("${KeyEvent.KEYCODE_SOFT_LEFT}-401"), WheelKeys.diAutoKeyCodes(keys))
        assertFalse(WheelKeys.needsCarPlayCallKeys(keys))
        assertEquals(keys, WheelKeys.decode(WheelKeys.encode(keys)))
        // One action per key: learning the same key for Up takes it from CarLink controls.
        assertEquals(mapOf(WheelAction.UP to 300, WheelAction.LEFT to 401), WheelKeys.assign(keys, WheelAction.UP, 300))
        // ":aa" learns which key is CarLink's through DiAuto's preferences, written per session.
        val aa = AaSessionSettings.values(UnifiedSettings(wheelKeys = keys), Transport.USB, null, VehicleProfile.GENERIC, "Car", 160).values
        assertEquals(300, aa[AaSessionSettings.CONTROLS_KEY])
        assertEquals(0, AaSessionSettings.values(UnifiedSettings(), Transport.USB, null, VehicleProfile.GENERIC, "Car", 160)
            .values[AaSessionSettings.CONTROLS_KEY])
    }

    /** #245: a button the car acts on by itself must do nothing in CarPlay and Android Auto. */
    @Test fun anIgnoredButtonHasNoActionAndAnActionEndsIgnoring() {
        var s = UnifiedSettings(wheelKeys = mapOf(WheelAction.NEXT to 87, WheelAction.VOICE to 84))
        s = WheelKeys.ignore(WheelKeys.ignore(s, 87), 88)
        assertEquals(mapOf(WheelAction.VOICE to 84), s.wheelKeys)
        assertEquals(setOf(87, 88), s.ignoredWheelKeys)
        assertEquals("87,88", AaSessionSettings.values(s, Transport.USB, null, VehicleProfile.GENERIC, "Car", 160)
            .values[AaSessionSettings.IGNORED_KEYS])
        s = WheelKeys.learned(s, WheelKeys.assign(s.wheelKeys, WheelAction.PREVIOUS, 88))
        assertEquals(setOf(87), s.ignoredWheelKeys)
        assertEquals(setOf(87, 88), WheelKeys.decodeIgnored(WheelKeys.encodeIgnored(setOf(88, 87))))
        // Volume, Back and rubbish in the file are never swallowed.
        assertEquals(setOf(87), WheelKeys.decodeIgnored("87,x,,${KeyEvent.KEYCODE_VOLUME_UP},${KeyEvent.KEYCODE_BACK}"))
        assertEquals(emptySet<Int>(), WheelKeys.decodeIgnored(null))
    }
}
