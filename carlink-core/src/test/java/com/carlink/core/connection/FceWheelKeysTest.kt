package com.carlink.core.connection

import android.app.Application
import android.content.Context
import android.view.KeyEvent
import com.carlink.core.core.Engine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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

    /** The car's source manager: takes only the sources in [takes], and records every call. */
    private class FakeCar(
        var now: String?,
        private val takes: Set<String>,
        private val list: List<Map<String, String>>,
        private val answer: String = "ok",
        private val onRequest: (String) -> Unit = {},
    ) : FceWheelKeys.CarSources {
        val calls = mutableListOf<String>()
        override fun present() = true
        override fun current() = now
        override fun request(name: String): String {
            calls += "request $name"
            onRequest(name)
            if (answer == "ok" && name in takes) now = name
            return answer
        }
        override fun release(name: String): String {
            calls += "release $name"
            return "ok"
        }
        override fun list(app: Context) = list
    }

    private val real = FceWheelKeys.carSources

    @After fun restore() {
        FceWheelKeys.carSources = real
        FceWheelKeys.setSession(null)
        FceWheelKeys.forgetSourceList()
    }

    private fun session(car: FakeCar, engine: Engine): FceWheelKeys.Session {
        FceWheelKeys.forgetSourceList()
        FceWheelKeys.carSources = car
        return FceWheelKeys.Session(RuntimeEnvironment.getApplication(), engine, true).also { FceWheelKeys.setSession(it) }
    }

    @Test fun aSessionThatEndedDuringTheWaitAsksForNoBluetoothFallback() {
        // The phone is unplugged while the car is asked for "app", which it does not take.
        val car = FakeCar("avoff", takes = setOf("btaudio"), list = cs75, onRequest = { FceWheelKeys.setSession(null) })
        val s = session(car, Engine.ANDROID_AUTO)
        FceWheelKeys.begin(s)
        FceWheelKeys.end(s)
        // No Bluetooth request; the recorded "app" is still given back.
        assertEquals(listOf("request app", "release app"), car.calls)
        assertEquals("avoff", car.now)
    }

    @Test fun androidAutosFallbackStillGivesTheAppSourceBackOnTheCarsBluetooth() {
        // The car does not take "app" in time; Android Auto falls back to its Bluetooth and ends there.
        val car = FakeCar("avoff", takes = setOf("btaudio"), list = cs75)
        val s = session(car, Engine.ANDROID_AUTO)
        FceWheelKeys.begin(s)
        assertEquals("app", s.requested)
        assertEquals("btaudio", car.now)
        FceWheelKeys.end(s)
        assertEquals(listOf("request app", "request btaudio", "release app"), car.calls)
        assertNull(s.requested)
    }

    @Test fun carPlayGivesTheAppSourceBackAfterTheDriverChoseTheCarsBluetooth() {
        val car = FakeCar("avoff", takes = setOf("app"), list = cs75)
        val s = session(car, Engine.CARPLAY)
        FceWheelKeys.begin(s)
        car.now = "btaudio" // the wheel's Bluetooth key during the session
        FceWheelKeys.end(s)
        assertEquals(listOf("request app", "release app"), car.calls)
    }

    @Test fun androidAutoWithoutTheFallbackGivesTheAppSourceBackOnTheCarsBluetooth() {
        val car = FakeCar("avoff", takes = setOf("app"), list = cs75)
        val s = session(car, Engine.ANDROID_AUTO)
        FceWheelKeys.begin(s)
        car.now = "btaudio"
        FceWheelKeys.end(s)
        assertEquals(listOf("request app", "release app"), car.calls)
    }

    @Test fun theCarsBluetoothIsNeverGivenBack() {
        // No list: Android Auto asks for the car's Bluetooth, which stays after the session.
        val car = FakeCar("avoff", takes = setOf("btaudio"), list = emptyList())
        val s = session(car, Engine.ANDROID_AUTO)
        FceWheelKeys.begin(s)
        assertNull(s.requested)
        FceWheelKeys.end(s)
        assertEquals(listOf("request btaudio"), car.calls)
    }

    @Test fun aRefusedRequestIsNotGivenBack() {
        val car = FakeCar("avoff", takes = setOf("app"), list = cs75, answer = "refused RemoteException")
        val s = session(car, Engine.CARPLAY)
        FceWheelKeys.begin(s)
        FceWheelKeys.end(s)
        assertEquals(listOf("request app"), car.calls)
    }

    @Test fun nothingIsAskedForWhenTheSoundGoesThroughTheCarsBluetooth() {
        val car = FakeCar("avoff", takes = setOf("app", "btaudio"), list = cs75)
        FceWheelKeys.carSources = car
        val s = FceWheelKeys.Session(RuntimeEnvironment.getApplication(), Engine.ANDROID_AUTO, false)
        FceWheelKeys.begin(s)
        FceWheelKeys.end(s)
        assertEquals(emptyList<String>(), car.calls)
    }
}
