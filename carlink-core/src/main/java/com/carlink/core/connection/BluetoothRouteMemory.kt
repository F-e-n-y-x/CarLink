package com.carlink.core.connection

import android.content.Context
import com.carlink.core.core.Engine
import com.carlink.core.detect.KnownPhones

/** Which Bluetooth reaches the phone: this screen's own (Android's), or the stereo's separate module. */
enum class BluetoothRoute { OWN, MODULE }

/**
 * Over which Bluetooth wireless sessions really connected: per phone where the phone is certain, and the last
 * one per engine for a phone not seen yet. It decides before the probe's guess: a phone reached over the
 * module and also paired with Android made the probe call the module unused, and every later start
 * went out over a radio that never reached the phone (#183).
 */
class BluetoothRouteMemory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("carlink_bluetooth_route", Context.MODE_PRIVATE)

    /** Over which Bluetooth [engine] last connected, whichever phone it was. */
    fun last(engine: Engine): BluetoothRoute? = read(engine.name)

    /** Over which Bluetooth this phone last connected; null when it never did, or never for certain. */
    fun of(phoneAddress: String?): BluetoothRoute? = phoneAddress?.let { read(phoneKey(it)) }

    /**
     * [engine] connected over [route]. [phoneAddress] is the phone that did, null when that is not certain:
     * the module connects whichever phone is there. [asked] is the phone the start was for; without a certain
     * one it keeps no record that this session contradicts.
     */
    fun remember(engine: Engine, route: BluetoothRoute, phoneAddress: String?, asked: String? = phoneAddress) {
        prefs.edit().apply {
            putString(engine.name, route.name)
            putString(teacherKey(engine), (phoneAddress ?: asked)?.let(KnownPhones::normalize))
            if (phoneAddress != null) putString(phoneKey(phoneAddress), route.name)
            else if (asked != null && of(asked) != route) remove(phoneKey(asked))
        }.apply()
    }

    /** The driver forgot this phone: its own route goes, and an engine's last one that came from it. */
    fun forget(phoneAddress: String) {
        prefs.edit().apply {
            remove(phoneKey(phoneAddress))
            Engine.entries.filter { prefs.getString(teacherKey(it), null) == KnownPhones.normalize(phoneAddress) }
                .forEach { remove(it.name); remove(teacherKey(it)) }
        }.apply()
    }

    /** Everything, for the driver who goes back to CarLink's own judgement. */
    fun clear() = prefs.edit().clear().apply()

    private fun read(key: String): BluetoothRoute? =
        prefs.getString(key, null)?.let { runCatching { BluetoothRoute.valueOf(it) }.getOrNull() }

    private fun phoneKey(address: String) = "phone:${KnownPhones.normalize(address)}"
    private fun teacherKey(engine: Engine) = "${engine.name}:from"

    companion object {
        /** The engine whose running request tries the other Bluetooth once, and which one that is. Main process. */
        @Volatile var trying: Pair<Engine, BluetoothRoute>? = null
            internal set

        /** The route written into the engine for the current wireless attempt ([DeviceEnvironment.androidAutoRoute], [DeviceEnvironment.carPlayRoute]). */
        @Volatile internal var written: BluetoothRoute? = null
    }
}
