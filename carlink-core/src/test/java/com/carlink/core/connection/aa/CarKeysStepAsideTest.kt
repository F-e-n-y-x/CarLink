package com.carlink.core.connection.aa

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.view.KeyEvent
import com.andrerinas.openheadunit.HostIntegration
import com.carlink.core.connection.FceWheelKeys
import com.carlink.core.core.Engine
import com.carlink.core.diagnostics.FceKeys
import com.carlink.core.settings.CoagentUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A stereo with the FCE source service and Coagent's KEY_CHANGED: Coagent's Next and Previous step aside
 * only while the main process is registered with the FCE key service, and ":aa" learns that by broadcast.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class CarKeysStepAsideTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("aa", Context.MODE_PRIVATE)
    private val realSources = FceWheelKeys.carSources

    /** A car with the source service, whatever its key service does. */
    private object Sources : FceWheelKeys.CarSources {
        override fun present() = true
        override fun current() = "app"
        override fun request(name: String) = "ok"
        override fun release(name: String) = "ok"
        override fun list(app: Context) = emptyList<Map<String, String>>()
    }

    private class KeyService(private val takes: Boolean) : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (takes) reply!!.writeNoException() else reply!!.writeException(SecurityException("refused"))
            return true
        }
    }

    @Before fun coagentUnit() {
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "com.chinatsp.ifly" })
        CoagentUnit.install(app)
        AaEngineHooks.stepAsideForCarKeys(prefs)
        FceWheelKeys.carSources = Sources
    }

    @After fun restore() {
        FceWheelKeys.setSession(null)
        FceWheelKeys.forgetSourceList()
        FceWheelKeys.carSources = realSources
        FceKeys.stop()
        FceKeys.onKey = null
        FceKeys.findService = FceKeys::carKeyService
        AaEngineHooks.carKeysListening = false
        CoagentUnit.mediaKeysHandledElsewhere = { false }
        HostIntegration.extraKeyActions = emptyList()
        HostIntegration.extraKey = null
        HostIntegration.carSignalKey = "car_mode"
        HostIntegration.carSignalDayValue = 0
    }

    /** The main process opens a session, and ":aa" gets what it broadcast. */
    private fun connect(keyService: IBinder?, engine: Engine = Engine.ANDROID_AUTO) {
        FceKeys.findService = { keyService }
        val s = FceWheelKeys.Session(app, engine).also { FceWheelKeys.setSession(it) }
        FceWheelKeys.open(s)
        shadowOf(app).broadcastIntents.filter { it.getStringExtra(AaProtocol.EXTRA_COMMAND) == AaProtocol.COMMAND_CAR_KEYS }
            .forEach { AaCommandReceiver().onReceive(app, it) }
    }

    private fun coagentKey(code: String) =
        HostIntegration.extraKey!!(Intent(CoagentUnit.KEY_ACTION).putExtra("Key_code", code).putExtra("Key_state", "DOWN"))

    private val next = KeyEvent.KEYCODE_MEDIA_NEXT to true
    private val previous = KeyEvent.KEYCODE_MEDIA_PREVIOUS to true

    @Test fun aRegisteredListenerTakesNextAndPrevious() {
        connect(KeyService(takes = true))
        assertNull(coagentKey("NEXT"))
        assertNull(coagentKey("PRE"))
    }

    @Test fun aMissingKeyServiceLeavesThemToCoagent() {
        connect(null)
        assertEquals(next, coagentKey("NEXT"))
        assertEquals(previous, coagentKey("PRE"))
    }

    @Test fun aRefusedListenerLeavesThemToCoagent() {
        connect(KeyService(takes = true))
        connect(KeyService(takes = false)) // the next session: the last answer counts
        assertEquals(next, coagentKey("NEXT"))
        assertEquals(previous, coagentKey("PRE"))
    }

    @Test fun untilTheMainProcessSaysSoCoagentKeepsThem() {
        assertEquals(next, coagentKey("NEXT"))
    }

    @Test fun soundThroughTheCarsBluetoothLeavesThemToCoagent() {
        connect(KeyService(takes = true))
        prefs.edit().putBoolean(AaSessionSettings.MUSIC_VIA_BLUETOOTH_KEY, true).commit()
        assertEquals(next, coagentKey("NEXT"))
    }

    @Test fun carPlayDoesNotWakeTheAndroidAutoProcess() {
        connect(KeyService(takes = true), Engine.CARPLAY)
        assertEquals(false, AaEngineHooks.carKeysListening)
    }
}
