package com.carlink.core.connection

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReglinkKeysTest {
    @Test fun theProjectionButtonsMapToStandardKeys() {
        assertEquals(ReglinkKeyAction.PREVIOUS, ReglinkKeys.action(65))
        assertEquals(ReglinkKeyAction.NEXT, ReglinkKeys.action(66))
        assertEquals(ReglinkKeyAction.PLAY, ReglinkKeys.action(69))
        assertEquals(ReglinkKeyAction.PAUSE, ReglinkKeys.action(70))
        assertEquals(ReglinkKeyAction.PLAY_PAUSE, ReglinkKeys.action(72))
        assertEquals(ReglinkKeyAction.VOICE, ReglinkKeys.action(21))
        assertEquals(ReglinkKeyAction.ANSWER, ReglinkKeys.action(22))
        assertEquals(ReglinkKeyAction.HANG_UP, ReglinkKeys.action(23))
        assertEquals(ReglinkKeyAction.MODE, ReglinkKeys.action(18))

        assertEquals(KeyEvent.KEYCODE_MEDIA_PREVIOUS, ReglinkKeys.androidKeyCode(ReglinkKeyAction.PREVIOUS))
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT, ReglinkKeys.androidKeyCode(ReglinkKeyAction.NEXT))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY, ReglinkKeys.androidKeyCode(ReglinkKeyAction.PLAY))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PAUSE, ReglinkKeys.androidKeyCode(ReglinkKeyAction.PAUSE))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, ReglinkKeys.androidKeyCode(ReglinkKeyAction.PLAY_PAUSE))
        assertEquals(KeyEvent.KEYCODE_CALL, ReglinkKeys.androidKeyCode(ReglinkKeyAction.ANSWER))
        assertEquals(KeyEvent.KEYCODE_ENDCALL, ReglinkKeys.androidKeyCode(ReglinkKeyAction.HANG_UP))
        // CarLink handles these itself (panel / Siri or the Assistant).
        assertNull(ReglinkKeys.androidKeyCode(ReglinkKeyAction.VOICE))
        assertNull(ReglinkKeys.androidKeyCode(ReglinkKeyAction.MODE))
    }

    @Test fun volumePowerAndTheStereoSownKeysAreLeftAlone() {
        // Volume, power, Source, Mute, Navi, Music, Radio, Settings, the app keys and the D-pad.
        for (code in listOf(15, 16, 17, 19, 20, 24, 25, 26, 28, 31, 33, 40, 41, 42, 43, 48, 49, 60, 61, 62, 63, 64)) {
            assertNull("$code", ReglinkKeys.action(code))
        }
        assertNull(ReglinkKeys.action(0))
        assertNull(ReglinkKeys.action(1000))
    }
}
