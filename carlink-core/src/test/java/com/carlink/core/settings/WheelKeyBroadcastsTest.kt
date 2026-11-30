package com.carlink.core.settings

import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Looper
import android.view.KeyEvent
import com.andrerinas.openheadunit.connection.carkey.CarKeyBroadcastReceiver
import com.carlink.core.connection.FytZLinkBridge
import com.carlink.core.settings.DuplicateKeyGate.Source.BROADCAST
import com.carlink.core.settings.DuplicateKeyGate.Source.ENGINE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27, 35], application = Application::class)
class WheelKeyBroadcastsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun keys(intent: Intent): List<Pair<Int, Boolean>> {
        val got = mutableListOf<Pair<Int, Boolean>>()
        WheelKeyBroadcasts.receiver { code, down -> got += code to down }.onReceive(app, intent)
        return got
    }

    /** To CarLink's receiver only: Robolectric also lists DiAuto's manifest receiver, which CarLink keeps off outside Android Auto. */
    private fun deliver(intent: Intent) = shadowOf(app).registeredReceivers
        .filter { it.broadcastReceiver is CarKeyBroadcastReceiver && it.intentFilter.hasAction(intent.action) }
        .forEach { it.broadcastReceiver.onReceive(app, intent) }

    @Test fun stereoBroadcastsGetDiAutosKeyCodes() {
        // Microntek: press and release come separately, with the stereo's key code.
        assertEquals(listOf(87 to true), keys(Intent("com.microntek.irkeyDown").putExtra("keyCode", 87)))
        assertEquals(listOf(87 to false), keys(Intent("com.microntek.irkeyUp").putExtra("keyCode", 87)))
        // FlyAudio C3: action 0 is the press.
        assertEquals(listOf(312 to true), keys(Intent("android.intent.action.C3_HARDKEY")
            .putExtra("android.intent.extra.c3_hardkey_keycode", 312).putExtra("android.intent.extra.c3_hardkey_action", 0)))
        // One-shot protocols are a click on DiAuto's virtual ids.
        assertEquals(listOf(1005 to true, 1005 to false), keys(Intent("com.nwd.action.ACTION_KEY_VALUE").putExtra("extra_key_value", 5.toByte())))
        assertEquals(listOf(2002 to true, 2002 to false), keys(Intent("com.eryanet.music.next")))
        assertEquals(listOf(3002 to true, 3002 to false), keys(Intent("com.bz.action.phone.hangup")))
        // OEM media buttons carry a KeyEvent; repeats are dropped.
        val hy = Intent("hy.intent.action.MEDIA_BUTTON")
        assertEquals(listOf(88 to true), keys(hy.putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, 88))))
        assertEquals(emptyList<Pair<Int, Boolean>>(), keys(Intent("hy.intent.action.MEDIA_BUTTON")
            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(0, 0, KeyEvent.ACTION_DOWN, 88, 1))))
        // Nothing usable: no key.
        assertEquals(emptyList<Pair<Int, Boolean>>(), keys(Intent("com.microntek.irkeyDown")))
    }

    @Test fun theSystemMediaButtonIsLeftToMediaSessions() {
        assertFalse(Intent.ACTION_MEDIA_BUTTON in WheelKeyBroadcasts.ACTIONS)
        assertTrue("com.microntek.irkeyDown" in WheelKeyBroadcasts.ACTIONS)
    }

    @Test fun fytMainServerKeyCommandsArePressesOfTheirCode() {
        val zlink = Intent(FytZLinkBridge.ACTION).putExtra("command", "REQ_SPEC_FUNC_CMD")
        assertTrue(FytZLinkBridge.ACTION in WheelKeyBroadcasts.ACTIONS)
        assertEquals(listOf(1500 to true, 1500 to false), keys(Intent(zlink).putExtra("specFuncCode", 1500)))
        assertEquals(listOf(5 to true, 5 to false), keys(Intent(zlink).putExtra("specFuncCode", 5)))
        assertEquals(emptyList<Pair<Int, Boolean>>(), keys(Intent(FytZLinkBridge.ACTION).putExtra("status", "CONNECTED")))
    }

    @Test fun aStereoCommandAfterTheSameKeyOnTheCarPlayScreenIsDropped() {
        // FYT's answer key as KEYCODE_CALL on the CarPlay screen, then as MainServer's command 5 (Robolectric's clock stands still).
        assertFalse(WheelKeyBroadcasts.duplicateOnCarPlay(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CALL)))
        assertFalse(WheelKeyBroadcasts.duplicateOnCarPlay(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CALL)))
        assertFalse(WheelKeyBroadcasts.firstOnCarPlay(FytZLinkBridge.ANSWER))
        // A command with no key event acts.
        assertTrue(WheelKeyBroadcasts.firstOnCarPlay(FytZLinkBridge.SIRI))
    }

    @Test fun learnTakesABroadcastKeyOnItsReleaseAndStopsListeningOnClose() {
        if (Build.VERSION.SDK_INT < 33) {
            shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        }
        val main = shadowOf(Looper.getMainLooper())
        val learned = mutableListOf<Int>()
        WheelMediaLearning.listen(app, 15_000, learned::add).use {
            deliver(Intent("com.microntek.irkeyUp").putExtra("keyCode", 300)) // its press came before Learn
            deliver(Intent("com.microntek.irkeyDown").putExtra("keyCode", 24)) // volume is never learned
            deliver(Intent("com.microntek.irkeyUp").putExtra("keyCode", 24))
            main.idle()
            assertTrue(learned.isEmpty())
            deliver(Intent("com.microntek.irkeyDown").putExtra("keyCode", 300))
            main.idle()
            assertTrue(learned.isEmpty())
            deliver(Intent("com.microntek.irkeyUp").putExtra("keyCode", 300))
            main.idle()
            assertEquals(listOf(300), learned)
        }
        deliver(Intent("com.eryanet.music.next"))
        main.idle()
        assertEquals(listOf(300), learned)
    }

    @Test fun onlyLearnedButtonsGoToTheCarPlayScreen() {
        val keys = mapOf(WheelAction.NEXT to 2002, WheelAction.PLAY_PAUSE to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            WheelAction.LEFT to 312, WheelAction.CARLINK to 3001)
        assertTrue(WheelKeyBroadcasts.routesToCarPlay(keys, 2002, focused = true))
        assertTrue(WheelKeyBroadcasts.routesToCarPlay(keys, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, focused = true)) // learned as itself
        assertTrue(WheelKeyBroadcasts.routesToCarPlay(keys, 3001, focused = true))
        // Unlearned: volume, Back or any other code would reach Android's defaults on the CarPlay screen.
        assertFalse(WheelKeyBroadcasts.routesToCarPlay(keys, KeyEvent.KEYCODE_VOLUME_UP, focused = true))
        assertFalse(WheelKeyBroadcasts.routesToCarPlay(keys, KeyEvent.KEYCODE_BACK, focused = true))
        assertFalse(WheelKeyBroadcasts.routesToCarPlay(emptyMap(), 2002, focused = true))
        // CarLink's panel over CarPlay: only the controls button, which closes it.
        assertTrue(WheelKeyBroadcasts.routesToCarPlay(keys, 3001, focused = false))
        assertFalse(WheelKeyBroadcasts.routesToCarPlay(keys, 312, focused = false))
    }

    @Test fun onePressFromBothSourcesActsOnce() {
        val gate = DuplicateKeyGate()
        // A broadcast first, then the same press as a key event: the key event's press, repeat and release are dropped.
        assertTrue(gate.accept(BROADCAST, 87, down = true, now = 1_000))
        assertTrue(gate.accept(BROADCAST, 87, down = false, now = 1_002))
        assertFalse(gate.accept(ENGINE, 87, down = true, now = 1_010))
        assertFalse(gate.accept(ENGINE, 87, down = true, now = 1_600))
        assertFalse(gate.accept(ENGINE, 87, down = false, now = 1_700))
        // The other way round: the key event acts, the late broadcast is dropped through its release.
        assertTrue(gate.accept(ENGINE, 88, down = true, now = 5_000))
        assertFalse(gate.accept(BROADCAST, 88, down = true, now = 5_020))
        assertTrue(gate.accept(ENGINE, 88, down = false, now = 5_900))
        assertFalse(gate.accept(BROADCAST, 88, down = false, now = 5_910))
        // The next press, past the window, and other keys are not touched; one source alone is never dropped.
        assertTrue(gate.accept(BROADCAST, 87, down = true, now = 9_000))
        assertTrue(gate.accept(BROADCAST, 87, down = false, now = 9_001))
        assertTrue(gate.accept(BROADCAST, 87, down = true, now = 9_050))
        assertTrue(gate.accept(ENGINE, 85, down = true, now = 9_060))
    }
}
