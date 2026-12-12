package com.carlink.core.connection

import android.app.Application
import android.view.KeyEvent
import com.carlink.core.core.Engine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class FceWheelKeysTest {
    @Test fun onlyMediaKeysAreSentOn() {
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT, FceWheelKeys.mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PREVIOUS, FceWheelKeys.mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, FceWheelKeys.mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, FceWheelKeys.mediaKey(KeyEvent.KEYCODE_HEADSETHOOK))
        // Volume, seek and the car's own Bluetooth key (1043 on the CS75 Plus) stay with the car.
        assertNull(FceWheelKeys.mediaKey(KeyEvent.KEYCODE_VOLUME_UP))
        assertNull(FceWheelKeys.mediaKey(KeyEvent.KEYCODE_VOLUME_DOWN))
        assertNull(FceWheelKeys.mediaKey(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
        assertNull(FceWheelKeys.mediaKey(1043))
    }

    @Test fun theCarsBluetoothKeepsTheKeySoAPressNeverSkipsTwice() {
        assertFalse(FceWheelKeys.sendsKey(true, "btaudio"))
        assertFalse(FceWheelKeys.sendsKey(true, " BTAUDIO "))
        assertFalse(FceWheelKeys.sendsKey(true, "btphone"))
    }

    @Test fun anUnknownSourceOrSoundThroughBluetoothSendsNothing() {
        assertFalse(FceWheelKeys.sendsKey(true, null))
        assertFalse(FceWheelKeys.sendsKey(true, ""))
        assertFalse(FceWheelKeys.sendsKey(false, "avoff"))
        assertFalse(FceWheelKeys.sendsKey(false, "carplay"))
    }

    @Test fun anotherSourceWithSoundThroughCarLinkSendsTheKey() {
        assertTrue(FceWheelKeys.sendsKey(true, "avoff"))
        assertTrue(FceWheelKeys.sendsKey(true, "carplay"))
    }

    @Test fun aProjectionSourceIsPickedAndTheCarsPlayersNever() {
        val list = listOf("btaudio", "usb", "radio", "carplay", "avoff").map { mapOf("name" to it) }
        assertEquals("carplay", FceWheelKeys.pickSource(list))
        assertNull(FceWheelKeys.pickSource(listOf("btaudio", "btphone", "usb", "hdd", "rear", "avoff", "radio", "navi").map { mapOf("name" to it) }))
        assertNull(FceWheelKeys.pickSource(emptyList()))
    }

    @Test fun theSourceListIsReadFromTheCarsXml() {
        val xml = """
            <source>
              <channel name="media"/>
              <source_id name="radio" type="normal" channel="media" has_ui="true" priority="3"/>
              <source_id name="carplay" type="normal" channel="music" has_ui="false"/>
            </source>
        """.trimIndent()
        val entries = FceWheelKeys.parseSources(xml.byteInputStream())
        assertEquals(listOf("radio", "carplay"), entries.map { it["name"] })
        assertEquals("radio(normal,media,ui=true,p=3)", FceWheelKeys.describeSource(entries[0]))
        assertEquals("carplay", FceWheelKeys.pickSource(entries))
    }

    @Test fun androidAutoAsksForTheCarsBluetoothWithoutAnAppSource() {
        assertEquals("btaudio", FceWheelKeys.sourceToRequest(Engine.ANDROID_AUTO, true, "null", null))
        assertEquals("btaudio", FceWheelKeys.sourceToRequest(Engine.ANDROID_AUTO, true, null, null))
        // Already active, or a call running: nothing asked.
        assertNull(FceWheelKeys.sourceToRequest(Engine.ANDROID_AUTO, true, "btaudio", null))
        assertNull(FceWheelKeys.sourceToRequest(Engine.ANDROID_AUTO, true, "btphone", null))
    }

    @Test fun carPlayAsksOnlyForAProjectionSourceNeverTheCarsBluetooth() {
        assertNull(FceWheelKeys.sourceToRequest(Engine.CARPLAY, true, "null", null))
        assertEquals("carplay", FceWheelKeys.sourceToRequest(Engine.CARPLAY, true, "null", "carplay"))
        assertNull(FceWheelKeys.sourceToRequest(Engine.CARPLAY, true, "carplay", "carplay"))
    }

    @Test fun soundThroughTheCarsBluetoothAsksForNothing() {
        assertNull(FceWheelKeys.sourceToRequest(Engine.ANDROID_AUTO, false, "null", null))
        assertNull(FceWheelKeys.sourceToRequest(Engine.CARPLAY, false, "null", "carplay"))
    }

    // The CS75 Plus 2023's own list (res/raw/source_config.xml of its source app), in part.
    private val cs75 = listOf(
        mapOf("name" to "tuner", "type" to "normal", "channel" to "fm_tuner", "has_ui" to "true"),
        mapOf("name" to "usb", "type" to "normal", "channel" to "music", "has_ui" to "true"),
        mapOf("name" to "carlife", "type" to "normal", "channel" to "music", "has_ui" to "true"),
        mapOf("name" to "app", "type" to "normal", "channel" to "music"),
        mapOf("name" to "mirror_link", "type" to "normal", "channel" to "music"),
        mapOf("name" to "mirror_btaudio", "type" to "normal", "channel" to "bt_music"),
        mapOf("name" to "btaudio", "type" to "normal", "channel" to "bt_music", "has_ui" to "true"),
        mapOf("name" to "navi", "type" to "mix", "channel" to "navigation"),
    )

    @Test fun theCs75PlusAppSourceIsPickedNeverOneWithAScreen() {
        assertEquals("app", FceWheelKeys.pickSource(cs75))
        assertEquals("mirror_link", FceWheelKeys.pickSource(cs75.filter { it["name"] != "app" }))
        // carlife opens the car's own screen; mirror_btaudio is on the Bluetooth channel; navi is a mix source.
        assertNull(FceWheelKeys.pickSource(cs75.filter { it["name"] != "app" && it["name"] != "mirror_link" }))
    }

    @Test fun bothEnginesAskForTheAppSourceEvenOverTheCarsBluetooth() {
        assertEquals("app", FceWheelKeys.sourceToRequest(Engine.ANDROID_AUTO, true, "btaudio", "app"))
        assertEquals("app", FceWheelKeys.sourceToRequest(Engine.CARPLAY, true, "null", "app"))
        assertNull(FceWheelKeys.sourceToRequest(Engine.CARPLAY, true, "app", "app"))
        assertNull(FceWheelKeys.sourceToRequest(Engine.ANDROID_AUTO, true, "btphone", "app"))
        // With the app source active CarLink sends the keys itself.
        assertTrue(FceWheelKeys.sendsKey(true, "app"))
    }

    @Test fun theCarsOwnPlayersKeepTheKeySoAPressNeverActsTwice() {
        val own = FceWheelKeys.carOwnSources(cs75)
        // Sources with a screen of their own: the car's player already gets the key.
        assertFalse(FceWheelKeys.sendsKey(true, "usb", own))
        assertFalse(FceWheelKeys.sendsKey(true, "TUNER", own))
        assertFalse(FceWheelKeys.sendsKey(true, "carlife", own))
        assertFalse(FceWheelKeys.sendsKey(true, "btaudio", own))
        assertFalse(FceWheelKeys.sendsKey(true, "btphone", own))
        // CarLink's own source and the car's "null" source still send the key (seen working on a CS75 Plus).
        assertTrue(FceWheelKeys.sendsKey(true, "app", own))
        assertTrue(FceWheelKeys.sendsKey(true, "null", own))
        assertTrue(FceWheelKeys.sendsKey(true, "mirror_link", own))
        // Before the list is read: the car's Bluetooth and players.
        val known = FceWheelKeys.CAR_KEEPS + FceWheelKeys.CAR_PLAYERS
        assertFalse(FceWheelKeys.sendsKey(true, "usb", known))
        assertTrue(FceWheelKeys.sendsKey(true, "app", known))
    }
}
