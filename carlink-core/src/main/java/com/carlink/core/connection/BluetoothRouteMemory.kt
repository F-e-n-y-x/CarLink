package com.carlink.core.connection

import android.content.Context
import com.carlink.core.core.Engine
import com.carlink.core.detect.KnownPhones

/** Which Bluetooth reaches the phone: this screen's own (Android's), or the stereo's separate module. */
enum class BluetoothRoute { OWN, MODULE }

/**
 * Over which Bluetooth a wireless session last really reached a phone, per engine, and which phones
 * came through the stereo's module. It decides before the probe's guess: a phone reached over the
 * module and also paired with Android made the probe call the module unused, and every later start
 * went out over a radio that never reached the phone (#183).
 */
class BluetoothRouteMemory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("carlink_bluetooth_route", Context.MODE_PRIVATE)

    fun last(engine: Engine): BluetoothRoute? =
        prefs.getString(engine.name, null)?.let { runCatching { BluetoothRoute.valueOf(it) }.getOrNull() }

    /** [engine] reached a phone over [route]; [phoneAddress] is null while it is not certain which phone it is. */
    fun remember(engine: Engine, route: BluetoothRoute, phoneAddress: String?) {
        prefs.edit().apply {
            putString(engine.name, route.name)
            phoneAddress?.let { if (route == BluetoothRoute.MODULE) putBoolean(key(it), true) else remove(key(it)) }
        }.apply()
    }

    /** This phone last connected through the module, so its pairing with Android proves nothing about Android's radio. */
    fun viaModule(phoneAddress: String): Boolean = prefs.getBoolean(key(phoneAddress), false)

    /** The driver forgot this phone. What the engines learnt about the stereo stays. */
    fun forget(phoneAddress: String) = prefs.edit().remove(key(phoneAddress)).apply()

    private fun key(address: String) = "phone:${KnownPhones.normalize(address)}"

    companion object {
        /** The engine whose running request tries the module once, after this screen's Bluetooth got no answer. Main process. */
        @Volatile var trying: Engine? = null
            internal set

        /** The route written into the engine for the current wireless attempt ([Connection]'s writeSession). */
        @Volatile internal var written: BluetoothRoute? = null
    }
}
