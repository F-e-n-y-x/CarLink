package com.carlink.app.ui

import android.app.Application
import android.bluetooth.BluetoothManager
import android.os.Looper
import com.carlink.core.connection.Connection
import com.carlink.core.connection.SessionState
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.ExternalBluetoothProbe
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBluetoothDevice

/** A session reports its phone while it runs: Home's list is read again then, without a Bluetooth broadcast. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class CarLinkViewModelPhonesTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test fun aSessionThatStartsReadsThePhoneListAgain() {
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(true)
        // Otherwise the view model waits for this on another thread and reads the list once it is there.
        ExternalBluetoothProbe.await(app, 30_000)
        val vm = CarLinkViewModel(app)
        shadowOf(Looper.getMainLooper()).idle()
        val late = "AA:BB:CC:00:00:02"
        shadowOf(adapter).setBondedDevices(setOf(ShadowBluetoothDevice.newInstance(late)))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("read before the session started", vm.home.value.phones.any { it.address == late })

        val session = Connection.get(app)
        session.connect("AA:BB:CC:00:00:01", PhoneKind.ANDROID, "Pixel 8", Transport.WIRELESS)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("${session.state.value}", session.state.value != SessionState.Idle)
        assertTrue("${vm.home.value.phones}", vm.home.value.phones.any { it.address == late })
    }
}
