package com.carlink.app.ui

import android.view.KeyEvent
import com.carlink.core.settings.WheelAction
import org.junit.Assert.assertEquals
import org.junit.Test

/** A learned wheel knob walks CarLink's own screens in order (#106); a four-way pad keeps directions. */
class KnobStepTest {
    private val knob = mapOf(WheelAction.LEFT to KeyEvent.KEYCODE_DPAD_LEFT, WheelAction.RIGHT to KeyEvent.KEYCODE_DPAD_RIGHT)

    @Test fun learnedLeftAndRightStepFocusBackAndForward() {
        assertEquals(-1, knobStep(knob, KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(1, knobStep(knob, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals("other keys pass through", 0, knobStep(knob, KeyEvent.KEYCODE_ENTER))
    }

    @Test fun anyLearnedCodeCountsNotOnlyDpad() {
        val brackets = mapOf(WheelAction.LEFT to KeyEvent.KEYCODE_LEFT_BRACKET, WheelAction.RIGHT to KeyEvent.KEYCODE_RIGHT_BRACKET)
        assertEquals(-1, knobStep(brackets, KeyEvent.KEYCODE_LEFT_BRACKET))
        assertEquals(1, knobStep(brackets, KeyEvent.KEYCODE_RIGHT_BRACKET))
    }

    @Test fun aFourWayPadOrNothingLearnedKeepsPlainDirections() {
        assertEquals(0, knobStep(knob + (WheelAction.UP to KeyEvent.KEYCODE_DPAD_UP), KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(0, knobStep(knob + (WheelAction.DOWN to KeyEvent.KEYCODE_DPAD_DOWN), KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(0, knobStep(emptyMap(), KeyEvent.KEYCODE_DPAD_LEFT))
    }
}
