package com.carlink.core.entry

import android.app.Application
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Process
import android.os.UserManager
import com.carlink.core.connection.Connection
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowProcess
import org.robolectric.util.ReflectionHelpers

/** A USB attach before the user unlocks touches no CarLink state and ends the half-started process. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class DirectBootRouterTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private fun unlocked(value: Boolean) = shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(value)
    private fun route() = Robolectric.buildActivity(UsbRouterActivity::class.java,
        Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED)).create().get()

    @Before fun noBackendYet() {
        ReflectionHelpers.setStaticField(Connection::class.java, "instance", null)
        ReflectionHelpers.setStaticField(UsbWatcher::class.java, "instance", null)
    }

    @After fun reset() = ShadowProcess.clearKilledProcesses()

    @Test fun lockedAttachTouchesNothingAndEndsTheProcess() {
        unlocked(false)
        assertTrue(DirectBoot.isLocked(app))
        val router = route()
        assertTrue(router.isFinishing)
        assertTrue(ShadowProcess.wasKilled(Process.myPid()))
        assertNull(ReflectionHelpers.getStaticField<Any?>(Connection::class.java, "instance"))
        assertNull(ReflectionHelpers.getStaticField<Any?>(UsbWatcher::class.java, "instance"))
        assertTrue(java.io.File(app.applicationInfo.dataDir, "shared_prefs").list().isNullOrEmpty())
    }

    @Test fun unlockedAttachIsRoutedAsBefore() {
        unlocked(true)
        assertFalse(DirectBoot.isLocked(app))
        val router = route()
        assertTrue(router.isFinishing)
        assertFalse(ShadowProcess.wasKilled(Process.myPid()))
    }
}
