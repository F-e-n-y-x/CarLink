// CarLink: new file, see docs/VENDOR_CHANGES.md.
package com.shilapi.xcertplay.orchestration

import android.os.SystemClock
import com.shilapi.xcertplay.airplay.AirPlayKnobState

/**
 * Tells Back at the top of CarPlay from a tap on the car's icon: the iPhone sends `requestUI` for both.
 * Its answer to Back came about 0.1 s after the button (measured by cable, 2026-12-25), so a request
 * within [ANSWER_MILLIS] of Back belongs to it.
 */
internal class BackAtTop(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var held = false
    private var backAt: Long? = null

    /** What the knob sends to the iPhone, press and release. Any other button or turn after Back ends the wait. */
    @Synchronized
    fun sent(state: AirPlayKnobState, momentary: Boolean) {
        if (state.back || held) backAt = now()
        else if (state != AirPlayKnobState()) backAt = null
        held = state.back && !momentary
    }

    /** A finger on the screen: what comes next is its answer. Also forgets a press whose release never came. */
    @Synchronized
    fun touched() {
        backAt = null
        held = false
    }

    /** Whether a `requestUI` that arrives now is the iPhone's answer to Back. */
    @Synchronized
    fun answered(): Boolean = backAt?.let { now() - it <= ANSWER_MILLIS } == true

    companion object {
        const val ANSWER_MILLIS = 1_000L
    }
}
