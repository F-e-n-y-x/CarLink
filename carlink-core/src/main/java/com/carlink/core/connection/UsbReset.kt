package com.carlink.core.connection

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.util.Log
import com.andrerinas.openheadunit.connection.UsbNative

/**
 * A USB port reset: the phone sees an unplug and re-enumerates, ending its old session. Used by
 * Android Auto (`AaEngineAccess.resetUsb`, `:aa`) and wired CarPlay (DiPlay's
 * `CarPlayController.resetWiredUsb`, main process).
 */
internal object UsbReset {
    // USBDEVFS_RESET through libusb on our own fd; SELinux lets apps ioctl a usb_device they opened
    // (open-headunit eafe3261 recovers a stale accessory the same way).
    fun reset(context: Context, device: UsbDevice): Boolean {
        var connection: UsbDeviceConnection? = null
        var native: UsbNative? = null
        return try {
            connection = context.getSystemService(UsbManager::class.java)?.openDevice(device)
            if (connection == null) {
                Log.w(TAG, "USB reset: openDevice returned null (no permission?)")
                return false
            }
            native = UsbNative()
            if (!native.wrap(connection, 0, 0)) {
                Log.w(TAG, "USB reset: the device could not be wrapped for libusb")
                return false
            }
            native.reset()
            true
        } catch (e: Throwable) { // also SecurityException from openDevice
            Log.w(TAG, "USB reset threw ${e.javaClass.simpleName}: ${e.message}")
            false
        } finally {
            // libusb's context is released on every path; a failed wrap used to leave it behind.
            runCatching { native?.close() }
            runCatching { connection?.close() }
        }
    }

    private const val TAG = "CarLink-UsbReset"
}
