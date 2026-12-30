package com.carlink.core.entry

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.carlink.core.core.PhoneKind
import com.carlink.core.detect.KindEvidence
import com.carlink.core.detect.KnownPhones
import com.carlink.core.detect.PhoneClassifier
import com.carlink.core.connection.CarLinkCore
import com.carlink.core.connection.CarLinkHost
import com.carlink.core.connection.Connection
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.settings.CarLinkPreferences

/**
 * CarLink's boot and Bluetooth entry points (each engine's own receivers are removed from the
 * merged manifest). A phone is classified here; the engine is started by the host's main screen in the
 * foreground, which Android allows on every version, rather than from this background receiver.
 */
class SystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            in BOOT_ACTIONS -> {
                val on = CarLinkPreferences(context).startOnBoot
                // A wake can arrive while CarPlay or Android Auto is on screen (a stereo that only
                // dimmed): Home must not cover the picture then.
                val running = on && runCatching { Connection.get(context).state.value.isActive }.getOrDefault(false)
                // #23: a report must show whether this stereo sends any wake broadcast at all.
                EventLog.add("CarLink", "wake broadcast ${intent.action}; start with the car " +
                    when { !on -> "off"; running -> "on: a session is running, Home stays behind"; else -> "on: opening Home" })
                com.carlink.core.diagnostics.ProcessStartNote.onWake(context, intent.action)
                com.carlink.core.connection.BluetoothPower.turnOnIfWanted(context, "the wake")
                if (on && !running) CarLinkCore.config.host.openHome(context, CarLinkHost.OpenReason.BOOT)
                // A phone left on the cable across ignition can be listed only seconds after the wake.
                UsbWatcher.get(context).start()
            }
            BluetoothDevice.ACTION_ACL_CONNECTED -> onPhoneLink(context, intent, sdpDone = false)
            // Only delivered here on Android 7.x: since 8.0 an implicit ACTION_UUID never reaches
            // a manifest receiver, so the SDP answer is awaited at runtime (awaitSdp).
            BluetoothDevice.ACTION_UUID -> onPhoneLink(context, intent, sdpDone = true)
        }
    }

    @SuppressLint("MissingPermission") // Checked in hasBluetoothPermission().
    private fun onPhoneLink(context: Context, intent: Intent, sdpDone: Boolean) {
        val preferences = CarLinkPreferences(context)
        if (!preferences.autoConnectBluetooth) return
        if (preferences.autoConnectPaused) {
            // Shown in the report: a phone that connects and nothing happens is otherwise a mystery.
            EventLog.add("CarLink", "phone Bluetooth connected; automatic start paused after the driver stopped")
            return
        }
        if (!hasBluetoothPermission(context)) {
            EventLog.add("CarLink", "phone Bluetooth connected; ignored: Nearby devices permission not granted")
            return
        }
        val device = bluetoothDevice(intent) ?: return
        // Before anything else: neither Home, nor the debounce, nor another query may follow from our own one.
        if (Connection.get(context).readingServices(device.address, linkCameUp = !sdpDone)) {
            EventLog.add("CarLink", "Bluetooth link sdp=$sdpDone; ignored: CarLink is reading this phone's services after a failure")
            return
        }
        val uuids = if (sdpDone) parcelUuids(intent) else device.uuids?.map { it.uuid }?.toSet().orEmpty()
        val decision = classify(context, device, uuids)
        val kind = decision.kind
        EventLog.add("CarLink", "Bluetooth link sdp=$sdpDone; phone type: ${decision.describe()}")
        // A guess, or evidence that disagrees: read the services again, so the next decision has fresh records.
        if (kind != PhoneKind.UNKNOWN && !sdpDone && (decision.weak || decision.contradicted)) runCatching { device.fetchUuidsWithSdp() }
        if (kind == PhoneKind.UNKNOWN) {
            // No cached service records yet: ask once, and decide when the answer arrives.
            if (!sdpDone) awaitSdp(context, device)
            return
        }
        act(context, device, kind)
    }

    @SuppressLint("MissingPermission")
    private fun classify(context: Context, device: BluetoothDevice, uuids: Set<java.util.UUID>): KindEvidence.Decision {
        val info = PhoneClassifier.BluetoothDeviceInfo(
            address = device.address,
            name = runCatching { device.name }.getOrNull(),
            uuids = uuids,
            majorClass = runCatching { device.bluetoothClass?.majorDeviceClass }.getOrNull(),
        )
        return PhoneClassifier.decideBluetooth(info, KnownPhones(context).kindFactOf(device.address))
    }

    @SuppressLint("MissingPermission")
    private fun act(context: Context, device: BluetoothDevice, kind: PhoneKind) {
        val address = device.address
        // The phone of a running session reconnects its Bluetooth profiles (wireless CarPlay
        // and Android Auto use Bluetooth themselves); bringing Home forward would cover the picture.
        val running = Connection.get(context).state.value
        if (running.isActive) {
            Log.i(TAG, "Bluetooth $kind link during a ${running.engine} session; Home stays in the background")
            // Another phone: SessionManager offers a switch (the floating switcher shows it); the
            // session's own phone reconnecting its profiles is ignored there.
            Connection.get(context).onBluetoothPhone(address, kind, runCatching { device.name }.getOrNull())
            return
        }
        if (!debounce(context, address)) {
            Log.i(TAG, "Bluetooth $kind link debounced")
            return
        }
        EventLog.add("CarLink", "phone Bluetooth connected ($kind); opening Home")
        CarLinkCore.config.host.openHome(context, CarLinkHost.OpenReason.PHONE, address, kind, runCatching { device.name }.getOrNull())
    }

    /**
     * Starts an SDP query and waits (bounded) for its ACTION_UUID with a runtime receiver, which
     * Android still delivers to, keeping this broadcast alive meanwhile.
     */
    @SuppressLint("MissingPermission")
    private fun awaitSdp(context: Context, device: BluetoothDevice) {
        val app = context.applicationContext
        val pending = goAsync()
        val handler = Handler(Looper.getMainLooper())
        var finished = false
        lateinit var receiver: BroadcastReceiver
        val finish = {
            if (!finished) {
                finished = true
                runCatching { app.unregisterReceiver(receiver) }
                pending.finish()
            }
        }
        receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val answered = bluetoothDevice(intent) ?: return
                if (!answered.address.equals(device.address, ignoreCase = true)) return
                val decision = classify(app, answered, parcelUuids(intent))
                val kind = decision.kind
                EventLog.add("CarLink", "Bluetooth services read; phone type: ${decision.describe()}")
                if (kind != PhoneKind.UNKNOWN) act(app, answered, kind)
                finish()
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(BluetoothDevice.ACTION_UUID),
            ContextCompat.RECEIVER_EXPORTED)
        handler.postDelayed({
            if (!finished) Log.i(TAG, "Bluetooth SDP gave no answer in ${SDP_TIMEOUT_MILLIS / 1000} s")
            finish()
        }, SDP_TIMEOUT_MILLIS)
        if (runCatching { device.fetchUuidsWithSdp() }.getOrDefault(false) != true) {
            Log.i(TAG, "Bluetooth SDP query refused")
            handler.removeCallbacksAndMessages(null)
            finish()
        }
    }

    /** Cars send several ACL events per wake-up; act on the first one per phone. */
    private fun debounce(context: Context, address: String): Boolean {
        val prefs = context.getSharedPreferences("carlink_bluetooth_wake", Context.MODE_PRIVATE)
        val key = KnownPhones.normalize(address)
        val now = SystemClock.elapsedRealtime()
        // Time since boot repeats every drive: the same phone at a similar uptime after the next
        // ignition was ignored. Only an event of this boot debounces.
        val boot = runCatching { android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT) }
            .getOrDefault(-1)
        val previous = prefs.getLong(key, -1)
        val sameBoot = prefs.getInt("$key.boot", -2) == boot
        if (sameBoot && previous in 0..now && now - previous < DEBOUNCE_MILLIS) return false
        prefs.edit().putLong(key, now).putInt("$key.boot", boot).commit()
        return true
    }

    private fun hasBluetoothPermission(context: Context) = Build.VERSION.SDK_INT < 31 ||
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "CarLink-BT"

        /**
         * Boot, and the wake-ups of head units that sleep at ignition off instead of shutting down
         * (FYT, GLSX, MediaTek IPO, Microntek/MTCD): the list DiAuto's BootCompleteReceiver had.
         * Each must also be in the manifest's intent filter (SystemEventReceiverTest).
         */
        internal val BOOT_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
            "com.mediatek.intent.action.QUICKBOOT_POWERON",
            "com.mediatek.intent.action.BOOT_IPO",
            "com.fyt.boot.ACCON",
            "com.glsx.boot.ACCON",
            "android.intent.action.ACTION_MT_COMMAND_SLEEP_OUT",
            "com.cayboy.action.ACC_ON",
            "com.carboy.action.ACC_ON",
            // Autochips-style quick boot (the stereo sleeps instead of powering off).
            "autochips.intent.action.QB_POWERON",
        )
        private const val DEBOUNCE_MILLIS = 15_000L

        /** SDP usually answers in 1–5 s; stays well inside a background broadcast's 60 s limit. */
        private const val SDP_TIMEOUT_MILLIS = 12_000L

        private fun bluetoothDevice(intent: Intent): BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

        private fun parcelUuids(intent: Intent): Set<java.util.UUID> {
            val values = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID, ParcelUuid::class.java)?.toList()
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID)?.filterIsInstance<ParcelUuid>()
            }
            return values.orEmpty().map { it.uuid }.toSet()
        }
    }
}
