package com.carlink.core.connection

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Process
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport

/**
 * Android refuses USB access (silently: hasPermission is false, openDevice throws, the Allow dialog
 * comes back for ever) to a device that can capture audio while Microphone access is off in Quick
 * settings, and to one that can capture video while Camera access is off (AOSP
 * `UsbUserPermissionManager.hasPermission`). An iPhone lists a USB audio interface, so it is
 * blocked by the Microphone switch. The switch's own state needs a system permission, so it is read
 * from the app-op the switch restricts, and only for a permission CarLink holds.
 */
object UsbSensorPrivacy {
    private const val APPLE = 0x05AC

    data class Capture(val audio: Boolean, val video: Boolean)

    /** Pure: which capture classes the device lists, in any configuration; Apple is always audio-capable. */
    fun capture(vendorId: Int, interfaceClasses: List<Int>): Capture = Capture(
        audio = vendorId == APPLE || UsbConstants.USB_CLASS_AUDIO in interfaceClasses,
        video = UsbConstants.USB_CLASS_VIDEO in interfaceClasses,
    )

    /** Pure: the problems that block [capture] given the switches. */
    fun problems(capture: Capture, micBlocked: Boolean, cameraBlocked: Boolean): List<Problem> = buildList {
        if (capture.audio && micBlocked) add(Problem.MIC_PRIVACY)
        if (capture.video && cameraBlocked) add(Problem.CAMERA_PRIVACY)
    }

    fun capture(device: UsbDevice): Capture {
        val classes = buildList {
            for (c in 0 until device.configurationCount) {
                val config = device.getConfiguration(c)
                for (i in 0 until config.interfaceCount) add(config.getInterface(i).interfaceClass)
            }
        }
        return capture(device.vendorId, classes)
    }

    /** The USB device a request carries; a CarPlay request without one is still an Apple device. */
    private fun captureOf(request: SessionRequest): Capture? {
        if (request.transport != Transport.USB) return null
        val device = runCatching {
            if (Build.VERSION.SDK_INT >= 33) request.usbAttach?.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else @Suppress("DEPRECATION") request.usbAttach?.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
        }.getOrNull()
        return device?.let(::capture) ?: Capture(audio = request.engine == Engine.CARPLAY, video = false)
    }

    fun problems(context: Context, request: SessionRequest): List<Problem> {
        val capture = captureOf(request) ?: return emptyList()
        return problems(capture, micBlocked(context), cameraBlocked(context))
    }

    fun micBlocked(context: Context): Boolean = blocked(context, Manifest.permission.RECORD_AUDIO, AppOpsManager.OPSTR_RECORD_AUDIO)

    fun cameraBlocked(context: Context): Boolean = blocked(context, Manifest.permission.CAMERA, AppOpsManager.OPSTR_CAMERA)

    /**
     * Sensor privacy exists from Android 12. With the permission held, an app-op that is not allowed is the
     * switch. shortcut: not verified on a device; if the op does not follow the switch this reads "not
     * blocked" (the earlier behaviour). Foreground-only counts as allowed.
     */
    private fun blocked(context: Context, permission: String, op: String): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        val app = context.applicationContext
        if (app.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) return false
        val mode = runCatching {
            app.getSystemService(AppOpsManager::class.java)?.unsafeCheckOpNoThrow(op, Process.myUid(), app.packageName)
        }.getOrNull() ?: return false
        return mode == AppOpsManager.MODE_IGNORED || mode == AppOpsManager.MODE_ERRORED
    }
}
