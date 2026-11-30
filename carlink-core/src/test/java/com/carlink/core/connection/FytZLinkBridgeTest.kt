package com.carlink.core.connection

import android.app.Application
import android.content.Intent
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.settings.CarLinkPreferences
import com.carlink.core.settings.WheelAction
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
        assertNull("not announced: the stereo's keys are ignored", FytZLinkBridge.action(key(1500), emptySet()))
    }

    @Test fun stereoKeysMapToSiriAndCallsOnlyWhileAnnounced() {
        assertNull(FytZLinkBridge.action(key(1500), emptySet()))
        FytZLinkBridge.follow(app, Transport.WIRELESS)
        assertEquals(WheelAction.VOICE, FytZLinkBridge.action(key(1500), emptySet()))
        assertEquals(WheelAction.ANSWER, FytZLinkBridge.action(key(5), emptySet()))
        assertEquals(WheelAction.HANG_UP, FytZLinkBridge.action(key(6), emptySet()))
        assertNull("media keys reach the MediaSession already", FytZLinkBridge.action(key(85), emptySet()))
        assertNull(FytZLinkBridge.action(Intent(FytZLinkBridge.ACTION).putExtra("status", "CONNECTED"), emptySet()))
    }

    @Test fun aLearnedCallButtonForTheSameActionWins() {
        FytZLinkBridge.follow(app, Transport.USB)
        val learned = setOf(WheelAction.ANSWER, WheelAction.VOICE)
        assertNull(FytZLinkBridge.action(key(5), learned))
        assertEquals(WheelAction.HANG_UP, FytZLinkBridge.action(key(6), learned))
        // A learned Siri button is another button: the wheel's voice key never arrives as a key on FYT.
        assertEquals(WheelAction.VOICE, FytZLinkBridge.action(key(1500), learned))
    }
}
