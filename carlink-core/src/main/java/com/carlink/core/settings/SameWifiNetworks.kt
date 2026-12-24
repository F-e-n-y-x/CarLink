package com.carlink.core.settings

import org.json.JSONArray
import org.json.JSONObject

/**
 * The saved Same Wi-Fi networks. [UnifiedSettings.homeWifi] is the first entry (what older versions
 * stored alone and what a blocked start names), [UnifiedSettings.moreWifis] the rest. A session uses the
 * entry whose name is the one this screen has joined ([pick]); an unsaved network falls back to the
 * first entry, so pre-flight reports SAME_WIFI_NOT_JOINED exactly as it did with one network.
 *
 * Other screens save a network with [add] (or `CarLinkViewModel.saveSameWifi(ssid, password)`).
 */
object SameWifiNetworks {
    private fun same(a: String, b: String) = a == b || a.trim().equals(b.trim(), ignoreCase = true)

    fun all(s: UnifiedSettings): List<WifiDetails> = listOf(s.homeWifi).filter { it.ssid.isNotEmpty() } + s.moreWifis

    private fun with(s: UnifiedSettings, list: List<WifiDetails>) =
        s.copy(homeWifi = list.firstOrNull() ?: WifiDetails(), moreWifis = list.drop(1))

    /** The saved entry for [joinedSsid] (named as the car sees it), else the first one. An exact name wins over a near match. */
    fun pick(s: UnifiedSettings, joinedSsid: String?): WifiDetails {
        if (joinedSsid == null) return s.homeWifi
        val list = all(s)
        return (list.firstOrNull { it.ssid == joinedSsid } ?: list.firstOrNull { same(it.ssid, joinedSsid) })
            ?.matchedTo(joinedSsid) ?: s.homeWifi
    }

    /** These settings with [UnifiedSettings.homeWifi] replaced by the entry for the joined network; what engines and pre-flight read. */
    fun forJoined(s: UnifiedSettings, joinedSsid: String?): UnifiedSettings = s.copy(homeWifi = pick(s, joinedSsid))

    /** Adds [w], or replaces the saved network with the same name. Without a password it is saved as an open network. */
    fun add(s: UnifiedSettings, w: WifiDetails, now: Long = System.currentTimeMillis()): UnifiedSettings {
        if (w.ssid.isEmpty()) return s
        val entry = w.copy(security = if (w.password.isEmpty()) WifiDetails.OPEN else "", lastUsed = now)
        val list = all(s)
        val at = list.indexOfFirst { same(it.ssid, w.ssid) }
        return with(s, if (at < 0) list + entry else list.toMutableList().also { it[at] = entry })
    }

    /** Saves [w] in the place of [old], whose name the driver corrected: left in the list, [old] could still be picked and block the start. */
    fun replace(s: UnifiedSettings, old: String?, w: WifiDetails, now: Long = System.currentTimeMillis()): UnifiedSettings {
        if (w.ssid.isEmpty() || old.isNullOrEmpty() || same(old, w.ssid)) return add(s, w, now)
        // The first of the two names keeps its place; [add] fills it in.
        val renamed = all(s).map { if (same(it.ssid, old)) it.copy(ssid = w.ssid) else it }
        return add(with(s, renamed.distinctBy { it.ssid.trim().lowercase() }), w, now)
    }

    fun remove(s: UnifiedSettings, ssid: String): UnifiedSettings = with(s, all(s).filterNot { same(it.ssid, ssid) })

    internal fun encode(list: List<WifiDetails>): String = JSONArray().apply {
        list.forEach { put(JSONObject().put("ssid", it.ssid).put("password", it.password).put("security", it.security).put("lastUsed", it.lastUsed)) }
    }.toString()

    /** Never throws: a damaged value reads as no list, and the single entry still loads. */
    internal fun decode(text: String?): List<WifiDetails> = runCatching {
        val a = JSONArray(text ?: return emptyList())
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            WifiDetails(it.getString("ssid"), it.optString("password"), it.optString("security"), it.optLong("lastUsed"))
        }.filter { it.ssid.isNotEmpty() }
    }.getOrDefault(emptyList())

    /** The password saved for exactly [ssid] in a stored list ([encode]), or null when that network is not saved. */
    fun savedPassword(storedList: String?, ssid: String): String? = decode(storedList).firstOrNull { it.ssid == ssid }?.password

    /**
     * The stored list plus the single `home_wifi_*` entry older versions (and a restored old backup) write:
     * that entry is first and wins for its own name. Saving mirrors the first entry back there.
     */
    internal fun merge(stored: List<WifiDetails>, legacy: WifiDetails): List<WifiDetails> {
        if (legacy.ssid.isEmpty()) return stored
        val old = stored.firstOrNull { it.ssid == legacy.ssid }
        val first = if (old != null && old.password == legacy.password) old else legacy
        return listOf(first) + stored.filterNot { it.ssid == legacy.ssid }
    }
}
