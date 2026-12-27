package com.carlink.core.connection.aa

import android.app.Application
import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** ":aa" presses play after the assistant only when the driver chose it: "pause the music" stays as said otherwise. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PlayAfterAssistantTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("aa", Context.MODE_PRIVATE)

    @Test fun offUntilTheDriverSwitchesItOn() {
        assertFalse(AaEngineHooks.playsAfterAssistant(prefs))
        prefs.edit().putBoolean(AaSessionSettings.RESUME_AFTER_ASSISTANT_KEY, true).commit()
        assertTrue(AaEngineHooks.playsAfterAssistant(prefs))
    }

    @Test fun neverWithTheSoundThroughTheCarsBluetooth() {
        prefs.edit().putBoolean(AaSessionSettings.RESUME_AFTER_ASSISTANT_KEY, true)
            .putBoolean(AaSessionSettings.MUSIC_VIA_BLUETOOTH_KEY, true).commit()
        assertFalse(AaEngineHooks.playsAfterAssistant(prefs))
    }
}
