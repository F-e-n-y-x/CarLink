package com.carlink.core.connection

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.settings.CarLinkPreferences

/**
 * Settings › Connection › "Turn on Bluetooth" (#255): for a stereo that starts with Bluetooth off. Off by default, and
 * only as the stereo wakes or CarLink opens, so a driver who turns Bluetooth off afterwards is not overruled.
 */
object BluetoothPower {
    /** Android 13 and later refuse this to every normal app (BluetoothAdapter.enable() always returns false). */
    fun possible(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk < Build.VERSION_CODES.TIRAMISU

    /** Turns Bluetooth on where the driver asked for it and it is off. A start that waits for it goes on by itself (Connection.watchRadios). */
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission") // Checked below; BLUETOOTH_ADMIN is an install-time permission.
    fun turnOnIfWanted(context: Context, why: String = "opening CarLink") {
        if (!possible() || !CarLinkPreferences(context).turnBluetoothOn) return
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        val result = when {
            adapter == null -> "this screen has no Bluetooth of its own"
            Build.VERSION.SDK_INT >= 31 && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
                PackageManager.PERMISSION_GRANTED -> "Nearby devices permission not granted"
            runCatching { adapter.isEnabled }.getOrDefault(false) -> return
            else -> runCatching { if (adapter.enable()) "asked Android" else "Android refused" }
                .getOrElse { "failed: ${it.javaClass.simpleName}" }
        }
        EventLog.add("CarLink", "Bluetooth is off at $why; turning it on: $result")
    }
}
