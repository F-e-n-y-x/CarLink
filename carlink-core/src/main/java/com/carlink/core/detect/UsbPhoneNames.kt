package com.carlink.core.detect

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.hardware.usb.UsbDevice
import com.carlink.core.connection.DeviceEnvironment
import com.carlink.core.core.PhoneKind
import java.util.Locale

/**
 * The name to show for a phone plugged in over USB. USB only reports generic names
 * ("iPhone", "SAMSUNG_Android"), so a name this phone gave an earlier session (found by its
 * USB serial) is used; failing that, as a guess, the driver's own paired phone of that kind: the one used last, else the only one ("Switch to Ayush's S25 Ultra?").
 */
object UsbPhoneNames {
    @SuppressLint("MissingPermission") // Bonded devices are read only when the permission allows; else the fallback.
    fun resolve(context: Context, kind: PhoneKind, device: UsbDevice): String {
        val app = context.applicationContext
        val known = KnownPhones(app)
        // Facts first: the USB ids and strings, and a name this very phone gave an earlier session (by its serial).
        val serial = runCatching { device.serialNumber }.getOrNull()?.takeIf { it.isNotBlank() }?.let { "usb:$it" }
        if (serial != null) {
            known.learn(serial, PhoneFacts.fromUsb(com.carlink.core.entry.UsbRouterActivity.describe(device), runCatching { device.manufacturerName }.getOrNull()))
            known.factsOf(serial).let { f -> f.name?.value ?: f.modelLabel() }?.let { return it }
        }
        val paired = runCatching {
            app.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
                .filter { known.kindOf(it.address) == kind }
                .mapNotNull { d -> d.name?.let { d.address to it } }
        }.getOrDefault(emptyList())
        val last = DeviceEnvironment.lastPhoneAddress(app)
        paired.firstOrNull { it.first.equals(last, ignoreCase = true) }?.let { return it.second }
        if (paired.size == 1) return paired.single().second
        return fallback(app, kind, runCatching { device.manufacturerName }.getOrNull())
    }

    internal fun fallback(app: Context, kind: PhoneKind, manufacturer: String?): String = when (kind) {
        PhoneKind.IPHONE -> PhoneIdentity.unnamed(app, kind)
        else -> PhoneIdentity.unnamed(app, kind, manufacturer?.takeIf { it.isNotBlank() }
            ?.lowercase(Locale.ROOT)?.replaceFirstChar { it.titlecase(Locale.ROOT) })
    }
}
