package com.carlink.core.connection.aa

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.KeyEvent
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.HostIntegration
import com.andrerinas.openheadunit.aap.AapTransport
import com.andrerinas.openheadunit.aap.MediaKeyRoutingPolicy
import com.andrerinas.openheadunit.connection.CommManager
import com.andrerinas.openheadunit.main.BackgroundNotification
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.util.concurrent.CopyOnWriteArrayList

/** DiAuto's Application without its engine start. */
class QuietEngineApp : App() {
    override fun initializesAndroidAutoEngine() = false
}

/**
 * [AaProtocol.COMMAND_KEY] with DiAuto's media-key routing set to Never, down to the messages queued for
 * the phone: the key was already found to be CarLink's, so the setting must not drop it.
 */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = QuietEngineApp::class)
class CarKeyRoutingTest {
    private val app: App get() = RuntimeEnvironment.getApplication() as App
    private val comm: CommManager get() = App.provide(app).commManager
    private val queued = CopyOnWriteArrayList<Int>()
    private val receiver = AaCommandReceiver()

    private fun set(owner: Any, name: String, value: Any?) =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(owner, value)

    @Suppress("UNCHECKED_CAST")
    private fun state() = CommManager::class.java.getDeclaredField("_connectionState").apply { isAccessible = true }
        .get(comm) as MutableStateFlow<CommManager.ConnectionState>

    @Before fun aRunningSession() {
        HostIntegration.hostKey = null
        val parts = App.provide(app)
        parts.settings.mediaKeyRouting = MediaKeyRoutingPolicy.Mode.NEVER
        val transport = AapTransport(parts.audioDecoder, parts.videoDecoder,
            app.getSystemService(Context.AUDIO_SERVICE) as AudioManager, parts.settings, BackgroundNotification(app), app)
        // The transport's queue to the phone, recorded instead of written.
        set(transport, "sendHandler", object : Handler(Looper.getMainLooper()) {
            override fun dispatchMessage(msg: Message) { queued += msg.what }
        })
        set(comm, "_transport", transport)
        state().value = CommManager.ConnectionState.TransportStarted
        app.registerReceiver(receiver, IntentFilter(AaProtocol.ACTION_COMMAND))
    }

    @After fun endSession() {
        app.unregisterReceiver(receiver)
        set(comm, "_transport", null)
        state().value = CommManager.ConnectionState.Disconnected()
    }

    private fun settle(expected: Int) {
        // The command runs on the receiver's own thread, the queue on the main one.
        val end = System.nanoTime() + 5_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (queued.size >= expected) break
            Thread.sleep(20)
        } while (System.nanoTime() < end)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun aWheelKeyReachesThePhoneWithRoutingSetToNever() {
        for (key in listOf(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) {
            queued.clear()
            app.sendBroadcast(Intent(AaProtocol.ACTION_COMMAND).setPackage(app.packageName)
                .putExtra(AaProtocol.EXTRA_COMMAND, AaProtocol.COMMAND_KEY)
                .putExtra(AaProtocol.EXTRA_KEY_CODE, key))
            settle(expected = 2)
            assertEquals("key $key: pressed and released once", 2, queued.size)
        }
    }

    /** What the setting does to a key that comes in the ordinary way: the test above would fail there. */
    @Test fun theOrdinaryWayDropsIt() {
        comm.sendKey(KeyEvent.KEYCODE_MEDIA_NEXT, true)
        comm.sendKey(KeyEvent.KEYCODE_MEDIA_NEXT, false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, queued.size)
    }
}
