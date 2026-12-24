package com.carlink.core.connection

import android.content.Context
import com.carlink.core.core.Engine
import com.carlink.core.detect.KnownPhones
import com.carlink.core.settings.WirelessPath

/** The wireless path that last connected, per phone and engine; tried first next time. */
class PathMemory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("carlink_path_memory", Context.MODE_PRIVATE)

    fun lastWorking(engine: Engine, phoneAddress: String): WirelessPath? =
        prefs.getString(key(engine, phoneAddress), null)?.let { runCatching { WirelessPath.valueOf(it) }.getOrNull() }

    fun remember(engine: Engine, phoneAddress: String, path: WirelessPath) {
        prefs.edit().putString(key(engine, phoneAddress), path.name).apply()
    }

    /** It connected on a path the driver took for one attempt: proof of a wireless phone, not the path to try first. */
    fun rememberOnce(engine: Engine, phoneAddress: String) {
        prefs.edit().putBoolean(onceKey(engine, phoneAddress), true).apply()
    }

    /** This phone has connected wirelessly here, on whatever path. */
    fun wasWireless(engine: Engine, phoneAddress: String): Boolean =
        lastWorking(engine, phoneAddress) != null || prefs.contains(onceKey(engine, phoneAddress))

    fun forget(phoneAddress: String) {
        prefs.edit().apply { Engine.entries.forEach { remove(key(it, phoneAddress)); remove(onceKey(it, phoneAddress)) } }.apply()
    }

    private fun onceKey(engine: Engine, address: String) = "once:" + key(engine, address)

    private fun key(engine: Engine, address: String) = "${engine.name}:${KnownPhones.normalize(address)}"
}
