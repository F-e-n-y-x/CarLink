package com.carlink.core.entry

import android.app.Activity
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import com.carlink.core.core.PhoneKind
import com.carlink.core.detect.PhoneClassifier
import com.carlink.core.connection.Connection

/**
 * CarLink's only USB_DEVICE_ATTACHED handler (both engines' filters are removed from the merged
 * manifest). Accepting the system prompt here grants USB access to the whole package, so both
 * engine processes can open the phone. Peripherals are ignored without showing anything.
 */
class UsbRouterActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (DirectBoot.isLocked(this)) {
            // Stays direct-boot aware: the system's saved USB default (which grants USB access)
            // still reaches CarLink before unlock. But this process skipped CarLink's start-up
            // (CarLinkApplication), so it ends; after unlock the boot broadcast starts a fresh one
            // whose UsbWatcher finds the phone still on the cable.
            Log.i(TAG, "USB attach before the user unlocked; routed after unlock")
            finish()
            android.os.Process.killProcess(android.os.Process.myPid())
            return
        }
        route(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        route(intent)
        finish()
    }

    private fun route(intent: Intent) {
        if (intent.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        val device = usbDevice(intent) ?: return
        val kind = PhoneClassifier.classifyUsb(describe(device))
        Log.i(TAG, "USB ${"%04x:%04x".format(device.vendorId, device.productId)} -> $kind")
        com.carlink.core.diagnostics.EventLog.add("USB", "${"%04x:%04x".format(device.vendorId, device.productId)} -> $kind")
        if (kind == PhoneKind.UNKNOWN) return
        if (!UsbWatcher.get(this).claim(device)) {
            Log.i(TAG, "USB attach already routed by the watcher")
            return
        }
        val name = com.carlink.core.detect.UsbPhoneNames.resolve(this, kind, device)
        // The attach intent carries the UsbDevice: DiPlay reads it for a wired iPhone, and the
        // Android Auto engine switches that exact phone to accessory mode.
        Connection.get(this).onUsbPhone(kind, name, intent)
    }

    companion object {
        private const val TAG = "CarLink-USB"

        fun usbDevice(intent: Intent): UsbDevice? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

        fun describe(device: UsbDevice) = PhoneClassifier.UsbDeviceInfo(
            vendorId = device.vendorId,
            productId = device.productId,
            interfaces = (0 until device.interfaceCount).map { index ->
                val usbInterface = device.getInterface(index)
                PhoneClassifier.UsbInterfaceInfo(
                    interfaceClass = usbInterface.interfaceClass,
                    subclass = usbInterface.interfaceSubclass,
                    protocol = usbInterface.interfaceProtocol,
                    hasBulkEndpoint = (0 until usbInterface.endpointCount)
                        .any { usbInterface.getEndpoint(it).type == UsbConstants.USB_ENDPOINT_XFER_BULK },
                )
            },
            productName = runCatching { device.productName }.getOrNull(),
        )
    }
}
