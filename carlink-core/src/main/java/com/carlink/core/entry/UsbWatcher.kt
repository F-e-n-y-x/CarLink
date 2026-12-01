package com.carlink.core.entry

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.carlink.core.core.PhoneKind
import com.carlink.core.detect.HeadUnitDetector
import com.carlink.core.detect.PhoneClassifier
import com.carlink.core.connection.Connection

/**
 * Finds phones on USB while CarLink is open, without relying on the system's attach dispatch.
 *
 * Android only launches UsbRouterActivity when CarLink wins the USB_DEVICE_ATTACHED resolution.
 * An iPhone also exposes a PTP (photo) interface, so Photos and the MTP host compete for it and
 * the system may show a chooser or pick another app. While CarLink runs, it therefore scans the
 * connected devices and listens for attach/detach itself; each engine then asks for USB access.
 * On FYT units the system sends an iPhone's attach broadcast only to FYT's own app, so there it
 * also re-scans for Apple devices every [APPLE_SCAN_MS].
 */
class UsbWatcher private constructor(context: Context) {
    private val app = context.applicationContext
    private val usb = app.getSystemService(UsbManager::class.java)
    private val handled = mutableSetOf<String>()
    private var registered = false
    private val handler = Handler(Looper.getMainLooper())
    private val appleScan = object : Runnable {
        override fun run() {
            usb?.deviceList?.values.orEmpty().filter { it.vendorId == PhoneClassifier.APPLE_VENDOR_ID }.forEach(::route)
            handler.postDelayed(this, APPLE_SCAN_MS)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = UsbRouterActivity.usbDevice(intent) ?: return
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> routeAfterSystemDispatch(device)
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    handled -= device.deviceName
                    Connection.get(app).onUsbDetached()
                }
            }
        }
    }

    /**
     * Starts watching (once per process) and routes phones already plugged in. Called when the
     * main process starts and again whenever Home opens, so a phone plugged in while CarLink was
     * closed is still picked up.
     */
    fun start() {
        if (!registered) {
            registered = true
            val filter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            if (HeadUnitDetector.isFyt) handler.postDelayed(appleScan, APPLE_SCAN_MS)
        }
        val present = usb?.deviceList?.values.orEmpty()
        handled.retainAll(present.map { it.deviceName }.toSet())
        present.forEach(::route)
    }

    fun stop() {
        if (!registered) return
        registered = false
        handler.removeCallbacks(appleScan)
        runCatching { app.unregisterReceiver(receiver) }
    }

    /**
     * Marks this attach as routed; false when it already was. The system's attach dispatch
     * (UsbRouterActivity) and this watcher both see a plug-in while CarLink runs, and a later
     * scan (Home opening) must not start a second time for a phone that is still plugged in.
     */
    fun claim(device: UsbDevice): Boolean = handled.add(device.deviceName)

    /**
     * The system's own attach dispatch (UsbRouterActivity, or Samsung's "Open with" chooser where the driver can tick
     * Always, which then grants USB access on every plug) runs at the same moment as this broadcast. Starting a
     * session at once opened CarPlayHostActivity over the chooser and paused it (Tab S9 log, 2026-12-01 19:57:49),
     * so the driver could never choose. Wait until the router claims the phone, and while CarLink is covered by
     * another screen keep waiting (up to [COVERED_WAIT_MS]) for the driver to answer it.
     */
    private fun routeAfterSystemDispatch(device: UsbDevice, waitedMs: Long = 0L) {
        handler.postDelayed({
            if (device.deviceName in handled) return@postDelayed // UsbRouterActivity routed it
            if (usb?.deviceList?.containsKey(device.deviceName) != true) return@postDelayed // unplugged meanwhile
            val granted = runCatching { usb.hasPermission(device) }.getOrDefault(false)
            val waited = waitedMs + POLL_MS
            val covered = !granted && !carLinkInFront()
            if (waited < SYSTEM_DISPATCH_MS || (covered && waited < COVERED_WAIT_MS)) routeAfterSystemDispatch(device, waited)
            else {
                com.carlink.core.diagnostics.EventLog.add("USB", "no system route in $waited ms; " +
                    "permission ${if (granted) "already granted (default for CarLink)" else "not granted"}")
                if (!granted) hintAlways(device)
                route(device)
            }
        }, POLL_MS)
    }

    /** Once: with "Always → CarLink" ticked in the system's USB dialog an iPhone connects without asking. */
    private fun hintAlways(device: UsbDevice) {
        if (device.vendorId != PhoneClassifier.APPLE_VENDOR_ID) return
        val prefs = app.getSharedPreferences("carlink_usb_hint", Context.MODE_PRIVATE)
        if (prefs.getBoolean("always_hint", false)) return
        prefs.edit().putBoolean("always_hint", true).apply()
        android.widget.Toast.makeText(app, com.carlink.core.R.string.carlink_core_usb_always_hint, android.widget.Toast.LENGTH_LONG).show()
    }

    // Only the caller's own processes are listed; IMPORTANCE_FOREGROUND is a resumed activity (Android 10+).
    private fun carLinkInFront(): Boolean = Build.VERSION.SDK_INT < 29 ||
        app.getSystemService(ActivityManager::class.java)?.runningAppProcesses.orEmpty()
            .any { it.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND }

    private fun route(device: UsbDevice) {
        if (!claim(device)) return
        val info = UsbRouterActivity.describe(device)
        val kind = PhoneClassifier.classifyUsb(info)
        if (PhoneClassifier.isAppleNonPhone(info)) {
            android.widget.Toast.makeText(app, com.carlink.core.R.string.carlink_core_ipad_no_carplay, android.widget.Toast.LENGTH_LONG).show()
        }
        Log.i(TAG, "USB ${"%04x:%04x".format(device.vendorId, device.productId)} -> $kind")
        com.carlink.core.diagnostics.EventLog.add("USB", "${"%04x:%04x".format(device.vendorId, device.productId)} -> $kind")
        if (kind == PhoneKind.UNKNOWN) return
        val attach = Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED).putExtra(UsbManager.EXTRA_DEVICE, device)
        Connection.get(app).onUsbPhone(kind, com.carlink.core.detect.UsbPhoneNames.resolve(app, kind, device), attach)
    }

    companion object {
        private const val TAG = "CarLink-USB"
        private const val APPLE_SCAN_MS = 2_000L
        private const val POLL_MS = 500L
        private const val SYSTEM_DISPATCH_MS = 1_000L
        private const val COVERED_WAIT_MS = 8_000L

        @Volatile private var instance: UsbWatcher? = null

        /** Lives as long as CarLink's main process, which also hosts the CarPlay picture. */
        fun get(context: Context): UsbWatcher =
            instance ?: synchronized(this) { instance ?: UsbWatcher(context).also { instance = it } }
    }
}
