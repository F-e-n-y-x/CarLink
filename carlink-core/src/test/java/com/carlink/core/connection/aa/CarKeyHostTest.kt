package com.carlink.core.connection.aa

import android.app.Application
import android.view.KeyEvent
import com.andrerinas.openheadunit.HostIntegration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The learned "CarLink controls" button keeps its meaning when a car key goes straight to the transport. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class CarKeyHostTest {
    @After fun reset() {
        HostIntegration.hostKey = null
    }

    @Test fun theLearnedButtonIsOfferedItsWholePressAndTaken() {
        val seen = mutableListOf<Int>()
        HostIntegration.hostKey = { event -> (event.keyCode == KeyEvent.KEYCODE_MEDIA_NEXT).also { if (it) seen += event.action } }
        assertTrue(AaEngineHooks.takenByHost(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), seen)
        assertFalse(AaEngineHooks.takenByHost(KeyEvent.KEYCODE_MEDIA_PREVIOUS))
    }

    @Test fun withoutAHostKeyNothingIsTaken() {
        HostIntegration.hostKey = null
        assertFalse(AaEngineHooks.takenByHost(KeyEvent.KEYCODE_MEDIA_NEXT))
    }
}
