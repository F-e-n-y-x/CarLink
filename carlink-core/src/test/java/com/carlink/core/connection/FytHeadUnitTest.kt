package com.carlink.core.connection

import android.app.Application
import android.content.ComponentName
import android.os.Looper
import com.andrerinas.openheadunit.connection.carkey.fyt.ModuleCallback
import com.andrerinas.openheadunit.connection.carkey.fyt.ModuleObject
import com.andrerinas.openheadunit.connection.carkey.fyt.RemoteModule
import com.andrerinas.openheadunit.connection.carkey.fyt.RemoteToolkit
import com.carlink.core.core.Engine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The Bluetooth watch's session-long toolkit binding: one per session, kept through a recovery pause, never leaked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FytHeadUnitTest {
    private class FakeModule : RemoteModule.Stub() {
        val registered = mutableListOf<Int>()
        val unregistered = mutableListOf<Int>()
        val commands = mutableListOf<Pair<Int, List<Int>>>()
        override fun cmd(cmdCode: Int, ints: IntArray?, floats: FloatArray?, strings: Array<String>?) {
            commands += cmdCode to (ints?.toList() ?: emptyList())
        }
        override fun get(getCode: Int, ints: IntArray?, floats: FloatArray?, strings: Array<String>?): ModuleObject? = null
        override fun register(callback: ModuleCallback, updateCode: Int, update: Int) { registered += updateCode }
        override fun unregister(callback: ModuleCallback, updateCode: Int) { unregistered += updateCode }
    }

    private val bt = FakeModule()
    private val mainModule = FakeModule()
    private val toolkit = object : RemoteToolkit.Stub() {
        override fun getRemoteModule(moduleCode: Int): RemoteModule? = when (moduleCode) { 0 -> mainModule; 2 -> bt; else -> null }
        override fun isMapApplication(moduleCode: Int) = 0
        override fun notify(moduleCode: Int, notification: String?) = Unit
        override fun procName(moduleCode: Int) = ""
        override fun sendToSyuServiceAudioInfo(moduleCode: Int, ints: IntArray?, floats: FloatArray?, strings: Array<String>?) = Unit
    }
    private lateinit var app: Application
    private val main get() = shadowOf(Looper.getMainLooper())
    private val bound get() = shadowOf(app).boundServiceConnections.size

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName("com.syu.ms", "app.ToolkitService"), toolkit)
    }

    @Test fun oneBindingPerSessionKeptThroughARecoveryPauseAndReleasedAtTheEnd() {
        val fyt = FytHeadUnit(app)
        fyt.engaged(Engine.CARPLAY)
        main.idle()
        assertEquals(1, bound)
        assertEquals(listOf(9, 13), bt.registered)

        fyt.engaged(Engine.CARPLAY) // a path switch: no second binding or registration
        fyt.engaged(null, keepSource = true) // a wireless recovery pause keeps the watch
        main.idle()
        fyt.engaged(Engine.CARPLAY) // the resume
        main.idle()
        assertEquals(1, bound)
        assertEquals(listOf(9, 13), bt.registered)
        assertTrue(bt.unregistered.isEmpty())

        fyt.engaged(null)
        main.idle()
        assertEquals(0, bound)
        assertEquals(listOf(9, 13), bt.unregistered)
        assertEquals("the audio source (APPID) is watched too", listOf(0), mainModule.registered)
        assertEquals(listOf(0), mainModule.unregistered)
    }

    /** #126: "disconnect" starts a service of the stereo's Car Link app, which would wake a force-stopped one. */
    @Test fun aForceStoppedCarLinkAppIsNotWoken() {
        fun disconnects(flags: Int): Int {
            shadowOf(app.packageManager).installPackage(android.content.pm.PackageInfo().apply {
                packageName = "com.syu.carlink"
                applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = "com.syu.carlink"; enabled = true; this.flags = flags }
            })
            val fyt = FytHeadUnit(app)
            fyt.engaged(Engine.CARPLAY)
            main.idle()
            val sent = generateSequence { shadowOf(app).nextStartedService }.count { it.action == "com.syu.carlink.disconnect" }
            fyt.engaged(null)
            main.idle()
            return sent
        }
        assertEquals(1, disconnects(flags = 0))
        assertEquals(0, disconnects(flags = android.content.pm.ApplicationInfo.FLAG_STOPPED))
    }

    @Test fun anEndBeforeTheBindingConnectedRegistersNothing() {
        val fyt = FytHeadUnit(app)
        fyt.engaged(Engine.CARPLAY)
        fyt.engaged(null)
        main.idle()
        assertEquals(0, bound)
        assertTrue(bt.registered.isEmpty())
    }

    @Test fun theLinkCutBindsForItselfWithOrWithoutTheSessionBinding() {
        val fyt = FytHeadUnit(app)
        val answers = mutableListOf<Boolean>()
        fyt.sendPhoneLinkCut(cut = false) { answers += it } // no session: the start-up restore
        main.idle()
        assertEquals(0, bound)

        fyt.engaged(Engine.CARPLAY)
        main.idle()
        fyt.sendPhoneLinkCut(cut = true) { answers += it }
        main.idle()
        assertEquals(1, bound) // its own binding is gone, the session's stays
        assertEquals(listOf(true, true), answers)
        assertEquals(listOf(13 to listOf(0), 13 to listOf(1)), bt.commands)

        fyt.engaged(null)
        main.idle()
        assertEquals(0, bound)
    }
}
