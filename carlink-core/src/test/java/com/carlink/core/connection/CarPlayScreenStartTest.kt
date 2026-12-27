package com.carlink.core.connection

import android.app.Application
import android.content.Intent
import android.hardware.usb.UsbManager
import android.util.AndroidRuntimeException
import com.shilapi.xcertplay.CarPlayHostIntegration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CarPlayScreenStartTest {
    private val screen = Intent("screen").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    private val attach = Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED).putExtra(UsbManager.EXTRA_DEVICE, "iPhone")
    private val started = mutableListOf<Intent>()

    @Test fun wirelessStartsTheScreenAsItIs() {
        CarPlayScreenStart.openFor(screen, null) { started += it }
        assertEquals(listOf("screen"), started.map { it.action })
    }

    @Test fun aWiredStartCarriesTheAttach() {
        CarPlayScreenStart.openFor(screen, attach) { started += it }
        assertEquals(listOf(UsbManager.ACTION_USB_DEVICE_ATTACHED), started.map { it.action })
        assertEquals("iPhone", started.single().getStringExtra(UsbManager.EXTRA_DEVICE))
    }

    /** #126: the stereo refuses the USB attach action, not the screen. */
    @Test fun aRefusedAttachIsTriedOnceWithoutIt() {
        CarPlayScreenStart.openFor(screen, attach) {
            started += it
            if (it.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) throw AndroidRuntimeException("could not be started")
        }
        assertEquals(CarPlayHostIntegration.ACTION_WIRED_IPHONE, started.last().action)
        assertFalse(started.last().hasExtra(UsbManager.EXTRA_DEVICE))
        assertEquals(screen.flags, started.last().flags)
        assertEquals(2, started.size)
    }

    @Test fun refusedTwiceIsAFailure() {
        val error = runCatching {
            CarPlayScreenStart.openFor(screen, attach) { started += it; throw AndroidRuntimeException("no") }
        }.exceptionOrNull()
        assertTrue(error is AndroidRuntimeException)
        assertEquals(2, started.size)
    }
}
