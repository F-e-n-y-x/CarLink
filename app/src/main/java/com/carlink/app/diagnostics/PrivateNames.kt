package com.carlink.app.diagnostics

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import com.carlink.core.detect.KnownPhones
import com.carlink.core.diagnostics.LogMasking
import com.carlink.core.settings.SameWifiNetworks
import com.carlink.core.settings.UnifiedSettingsStore
import com.carlink.core.settings.WifiEnvironmentReader

/** The phone and network [names] and the Wi-Fi passwords ([secrets]) this stereo knows: never in a shared log. */
class PrivateNames(val names: List<String> = emptyList(), val secrets: List<String> = emptyList()) {
    val mask = LogMasking.Names(names, secrets)

    companion object {
        /**
         * Each source on its own: without the Bluetooth permission, or with Bluetooth off, Android lists no
         * paired phone, and the names CarLink remembered itself still count. Call off the main thread.
         */
        fun read(context: Context): PrivateNames {
            fun <T> each(read: () -> List<T>): List<T> = LogSummaryReader.guarded(read) ?: emptyList()
            val saved = each { UnifiedSettingsStore(context).load().let { listOf(it.carHotspot) + SameWifiNetworks.all(it) } }
            val wifi = each { listOf(WifiEnvironmentReader.read(context)) }.firstOrNull()
            val networks = saved + listOfNotNull(wifi?.systemHotspot)
            return PrivateNames(
                names = (each { paired(context) } + each { KnownPhones(context).allNames().toList() } +
                    each { listOfNotNull(context.getSharedPreferences("diplay", Context.MODE_PRIVATE).getString("phone_name", null)) } +
                    networks.map { it.ssid } + listOfNotNull(wifi?.joinedSsid)).map { it.trim('"') }.filter { it.isNotBlank() }.distinct(),
                secrets = networks.map { it.password }.filter { it.isNotBlank() }.distinct(),
            )
        }

        /** Android's paired phones, and this screen's own Bluetooth name, which a driver may have chosen. */
        @SuppressLint("MissingPermission") // a SecurityException gives no names
        private fun paired(context: Context): List<String> {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            return runCatching { adapter?.bondedDevices.orEmpty().mapNotNull { it.name } }.getOrDefault(emptyList()) +
                listOfNotNull(runCatching { adapter?.name }.getOrNull()?.takeIf { it != Build.MODEL }) // the model is what a report needs
        }
    }
}
