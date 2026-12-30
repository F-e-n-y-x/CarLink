package com.carlink.core.connection

import android.app.Application
import android.content.Intent
import android.view.KeyEvent
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.settings.CarLinkPreferences
import com.carlink.core.settings.WheelAction
import com.carlink.core.settings.WheelKeyBroadcasts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class FytZLinkBridgeTest {
    private val app: Application = org.robolectric.RuntimeEnvironment.getApplication()
    private fun sent() = shadowOf(app).broadcastIntents.filter { it.action == FytZLinkBridge.ACTION }
    private fun key(code: Int) = Intent(FytZLinkBridge.ACTION).putExtra("command", "REQ_SPEC_FUNC_CMD").putExtra("specFuncCode", code)

    @After fun withdraw() = FytZLinkBridge.follow(app, null)

    @Test fun onlyAConnectedCarPlaySessionIsAnnounced() {
        val request = SessionRequest(Engine.CARPLAY, Transport.WIRELESS, "AA:BB", "iPhone")
        assertEquals(Transport.WIRELESS,
            FytZLinkBridge.connectedCarPlay(SessionState.Active(request, null, 1, SessionState.Phase.Connected)))
        assertNull(FytZLinkBridge.connectedCarPlay(SessionState.Active(request, null, 1, SessionState.Phase.Starting)))
        assertNull(FytZLinkBridge.connectedCarPlay(SessionState.Active(
            request.copy(engine = Engine.ANDROID_AUTO), null, 1, SessionState.Phase.Connected)))
        assertNull(FytZLinkBridge.connectedCarPlay(SessionState.Idle))
    }

    @Test fun announcesAndWithdrawsLikeZLinkToMainServerOnly() {
        FytZLinkBridge.follow(app, Transport.USB)
        FytZLinkBridge.follow(app, Transport.USB) // no repeat while nothing changed
        FytZLinkBridge.follow(app, null)
        val all = sent()
        assertEquals(listOf("CONNECTED", "MAIN_PAGE_SHOW", "MAIN_PAGE_HIDDEN", "DISCONNECT"), all.map { it.getStringExtra("status") })
        assertTrue(all.all { it.`package` == "com.syu.ms" })
        assertEquals("ios_carplay", all[0].getStringExtra("phoneType"))
        assertEquals("carplay_wired", all[0].getStringExtra("phoneMode"))
        assertEquals("carplay_wired", all[3].getStringExtra("phoneMode"))
    }

    @Test fun turnedOffItNeverAnnounces() {
        CarLinkPreferences(app).actAsZLink = false
        FytZLinkBridge.follow(app, Transport.WIRELESS)
        assertTrue(sent().isEmpty())
        assertNull("not announced: the stereo's keys are ignored", FytZLinkBridge.action(key(1500), emptyMap(), carPlayInFront = false))
    }

    @Test fun stereoKeysMapToSiriAndCallsOnlyWhileAnnounced() {
        assertNull(FytZLinkBridge.action(key(1500), emptyMap(), carPlayInFront = false))
        FytZLinkBridge.follow(app, Transport.WIRELESS)
        assertEquals(WheelAction.VOICE, FytZLinkBridge.action(key(1500), emptyMap(), carPlayInFront = false))
        assertEquals(WheelAction.ANSWER, FytZLinkBridge.action(key(5), emptyMap(), carPlayInFront = true))
        assertEquals(WheelAction.HANG_UP, FytZLinkBridge.action(key(6), emptyMap(), carPlayInFront = false))
        for (code in listOf(1500, 5, 6)) assertNull("an ignored button does nothing (#245)",
            FytZLinkBridge.action(key(code), emptyMap(), carPlayInFront = false, ignored = setOf(1500, 5, 6)))
        assertNull("media keys reach the MediaSession already", FytZLinkBridge.action(key(85), emptyMap(), carPlayInFront = false))
        assertNull(FytZLinkBridge.action(Intent(FytZLinkBridge.ACTION).putExtra("status", "CONNECTED"), emptyMap(), carPlayInFront = false))
    }

    @Test fun aLearnedCallButtonForTheSameActionWins() {
        FytZLinkBridge.follow(app, Transport.USB)
        // Answer and Siri learned on other buttons (codes the stereo sends as key events).
        val learned = mapOf(WheelAction.ANSWER to 300, WheelAction.VOICE to 301)
        assertNull(FytZLinkBridge.action(key(5), learned, carPlayInFront = false))
        assertEquals(WheelAction.HANG_UP, FytZLinkBridge.action(key(6), learned, carPlayInFront = false))
        // A learned Siri button is another button: the wheel's voice key never arrives as a key on FYT.
        assertEquals(WheelAction.VOICE, FytZLinkBridge.action(key(1500), learned, carPlayInFront = false))
    }

    @Test fun aLearnedStereoKeyIsThatButtonsAndCarLinkControlsNeverReachesTheIphone() {
        FytZLinkBridge.follow(app, Transport.USB)
        // The answer key (5) learned as CarLink controls, the voice key (1500) as play/pause, the hang-up key (6) as Siri.
        val learned = mapOf(WheelAction.CARLINK to 5, WheelAction.PLAY_PAUSE to 1500, WheelAction.VOICE to 6)
        // CarPlay in front: WheelKeyBroadcasts hands every learned code to the screen (hostKey for CarLink controls).
        assertNull(FytZLinkBridge.action(key(5), learned, carPlayInFront = true))
        assertNull(FytZLinkBridge.action(key(1500), learned, carPlayInFront = true))
        assertNull(FytZLinkBridge.action(key(6), learned, carPlayInFront = true))
        // Behind CarLink's screens: CarLink controls answers no call; a learned Siri or call action still acts.
        assertNull(FytZLinkBridge.action(key(5), learned, carPlayInFront = false))
        assertNull(FytZLinkBridge.action(key(1500), learned, carPlayInFront = false))
        assertEquals(WheelAction.VOICE, FytZLinkBridge.action(key(6), learned, carPlayInFront = false))
    }

    @Test fun whileLearnWaitsTheStereoKeyOnlyGetsLearnt() {
        FytZLinkBridge.follow(app, Transport.USB)
        WheelKeyBroadcasts.learning = true
        try {
            assertNull(FytZLinkBridge.action(key(5), emptyMap(), carPlayInFront = false))
            assertNull(FytZLinkBridge.action(key(1500), emptyMap(), carPlayInFront = false))
        } finally {
            WheelKeyBroadcasts.learning = false
        }
        assertEquals(WheelAction.VOICE, FytZLinkBridge.action(key(1500), emptyMap(), carPlayInFront = false))
    }

    @Test fun stereoKeysAreKeyCodesForLearnAndTheCarPlayScreen() {
        assertEquals(1500, FytZLinkBridge.keyCode(key(1500)))
        assertEquals(KeyEvent.KEYCODE_CALL, FytZLinkBridge.keyCode(key(5)))
        assertEquals(KeyEvent.KEYCODE_ENDCALL, FytZLinkBridge.keyCode(key(6)))
        assertNull(FytZLinkBridge.keyCode(key(85)))
        assertNull(FytZLinkBridge.keyCode(Intent(FytZLinkBridge.ACTION).putExtra("status", "CONNECTED")))
    }
}
