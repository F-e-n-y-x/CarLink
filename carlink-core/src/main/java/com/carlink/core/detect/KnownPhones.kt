package com.carlink.core.detect

import android.content.Context
import com.carlink.core.core.PhoneKind
import java.util.Locale

/**
 * Phones CarLink has identified, keyed by Bluetooth address. Filled when the driver picks a
 * phone type or a session succeeds, and seeded from DiPlay's chosen iPhone. DiAuto's Bluetooth
 * auto-start list is not a source: CarLink writes every Android Auto attempt's phone into it
 * (AaEngineAccess.setPokeTargets), so an iPhone wrongly started as Android Auto stayed "Android"
 * through it for good (module stereo, 2026-11-08).
 *
 * Written only by the main process; the ":aa" process never reads it.
 */
class KnownPhones(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The stored type; null for an unknown phone or one with only a name guess. */
    fun kindOf(address: String): PhoneKind? = kindFactOf(address)?.takeIf { it.source != FactSource.NAME }?.value

    /**
     * The stored type with its source, for [KindEvidence]. A type saved before sources were kept, and
     * the iPhone DiPlay has selected (CarLink selects every phone it starts CarPlay for, right or
     * wrong), count as assumptions only.
     */
    fun kindFactOf(address: String): Fact<PhoneKind>? {
        val key = normalize(address)
        val facts = factsOf(key)
        // A guess stored when any brand word counted ("Honor") is worth no more than its name is now.
        val fact = facts.kind?.takeIf { it.source != FactSource.NAME || KindEvidence.fromClearName(facts.name?.value) == it.value }
        if (fact != null && fact.source != FactSource.NAME) return fact
        prefs.getString(key, null)?.let { stored -> runCatching { PhoneKind.valueOf(stored) }.getOrNull() }
            ?.let { return Fact(it, FactSource.ASSUMED) }
        if (fact == null && key == carPlayPhone()) return Fact(PhoneKind.IPHONE, FactSource.ASSUMED)
        return fact
    }

    fun remember(address: String, kind: PhoneKind, source: FactSource = FactSource.SESSION): Unit = synchronized(LOCK) {
        if (kind == PhoneKind.UNKNOWN) return
        learn(address, PhoneFacts(kind = Fact(kind, source)))
        // A stronger earlier fact (say the driver's own choice) keeps its kind over a weaker later claim.
        factsOf(address).kind?.let { prefs.edit().putString(normalize(address), it.value.name).apply() }
    }

    /** Everything known about the phone, each field with its source (Diagnostics shows it). */
    fun factsOf(address: String): PhoneFacts =
        facts.getString(normalize(address), null)?.let { decode(normalize(address), it) } ?: PhoneFacts()

    private fun decode(address: String, line: String) = PhoneFacts.decode(line) { kind ->
        kind.engine?.let { com.carlink.core.connection.PathMemory(app).lastWorking(it, address) } != null
    }

    fun allFacts(): Map<String, PhoneFacts> = facts.all.mapNotNull { (k, v) -> (v as? String)?.let { k to decode(k, it) } }.toMap()

    /** Merges [found] into the phone's facts: a fact beats a guess, a stronger source wins, a generic value never replaces a real one. */
    fun learn(address: String, found: PhoneFacts): Unit = synchronized(LOCK) {
        val key = normalize(address)
        val merged = factsOf(key).merge(found)
        if (merged != factsOf(key)) facts.edit().putString(key, merged.encode()).apply()
        // A listed phone's plain type follows its facts ([all] reads it).
        merged.kind?.let { if (prefs.contains(key) && prefs.getString(key, null) != it.value.name) prefs.edit().putString(key, it.value.name).apply() }
    }

    /** Every phone CarLink knows, by normalized address (stored kinds, then the engines' own choices). */
    fun all(): Map<String, PhoneKind> {
        val out = linkedMapOf<String, PhoneKind>()
        prefs.all.forEach { (key, value) ->
            runCatching { PhoneKind.valueOf(value as String) }.getOrNull()?.let { out[normalize(key)] = it }
        }
        carPlayPhone()?.let { out.putIfAbsent(it, PhoneKind.IPHONE) }
        return out
    }

    fun forget(address: String): Unit = synchronized(LOCK) {
        prefs.edit().remove(normalize(address)).apply()
        names.edit().remove(normalize(address)).apply()
        peers.edit().remove(normalize(address)).apply()
        facts.edit().remove(normalize(address)).apply()
    }

    /**
     * Once per install: drops every stored ANDROID type that [connectedAsAndroid] cannot back up.
     * Up to 1.0.14 a Bluetooth guess (SDP records without iAP2) and every tap on Home saved the
     * type as fact, so an iPhone could stay "Android" for good; on a stereo whose Bluetooth is an
     * external module no later evidence ever corrects it (2026-11-08). Returns the addresses dropped.
     */
    fun dropUnprovenAndroid(connectedAsAndroid: (String) -> Boolean): List<String> {
        val done = app.getSharedPreferences(MIGRATIONS, Context.MODE_PRIVATE)
        if (done.getBoolean(KEY_UNPROVEN_ANDROID, false)) return emptyList()
        val dropped = prefs.all.filter { (address, kind) -> kind == PhoneKind.ANDROID.name && !connectedAsAndroid(address) }.keys.toList()
        prefs.edit().apply { dropped.forEach(::remove) }.apply()
        facts.edit().apply { dropped.forEach(::remove) }.apply()
        done.edit().putBoolean(KEY_UNPROVEN_ANDROID, true).apply()
        return dropped
    }

    /**
     * The phone's name as last seen (Android's paired list, a session, or the stereo's Bluetooth
     * module), so Home can list it where Android's own Bluetooth cannot (an external module).
     */
    fun nameOf(address: String): String? = label(address, names.getString(normalize(address), null))

    /** The one place a phone's name for the UI is decided: a generic "iPhone (2)" becomes the session's real name or model. */
    fun label(address: String, name: String?): String? =
        PhoneIdentity.label(name, peerOf(address))

    /** Every name a known phone has shown, as stored: what a shared log must hide, also without the Bluetooth permission. */
    fun allNames(): Set<String> =
        (names.all.values.mapNotNull { it as? String } + peers.all.values.mapNotNull { (it as? String)?.substringBefore('\t') } +
            allFacts().values.mapNotNull { it.name?.value }).filter { it.isNotBlank() }.toSet()

    fun rememberName(address: String, name: String?): Unit = synchronized(LOCK) {
        val clean = name?.trim()?.takeIf { it.isNotEmpty() && !it.equals(address, ignoreCase = true) } ?: return
        val stored = names.getString(normalize(address), null)
        if (PhoneIdentity.isGeneric(clean) && !PhoneIdentity.isGeneric(stored)) return // never a generic name over a real one
        if (stored != clean) names.edit().putString(normalize(address), clean).apply()
        learn(address, PhoneFacts(name = Fact(clean, FactSource.NAME)))
    }

    /** What the phone told a CarPlay session about itself (name, model, iOS), for a real name on Home. */
    fun peerOf(address: String): PhonePeer? =
        peers.getString(normalize(address), null)?.split('\t')?.takeIf { it.size == 3 }?.let { PhonePeer(it[0], it[1], it[2]) }

    fun rememberPeer(address: String, peer: PhonePeer) {
        if (peer.model.isBlank() && PhoneIdentity.isGeneric(peer.name)) return
        val line = listOf(peer.name, peer.model, peer.osVersion).joinToString("\t") { it.replace('\t', ' ').trim() }
        peers.edit().putString(normalize(address), line).apply()
        learn(address, PhoneFacts.fromCarPlay(peer))
    }

    private val facts get() = app.getSharedPreferences(FACTS, Context.MODE_PRIVATE)
    private val peers get() = app.getSharedPreferences(PEERS, Context.MODE_PRIVATE)
    private val names get() = app.getSharedPreferences(NAMES, Context.MODE_PRIVATE)

    /** DiPlay stores the iPhone chosen in its connection setup in its "diplay" preferences. */
    private fun carPlayPhone(): String? =
        app.getSharedPreferences("diplay", Context.MODE_PRIVATE).getString("phone_address", null)?.let(::normalize)

    companion object {
        /**
         * Every change reads the stored facts, merges and writes them back, from several instances and threads
         * (CarPlay names the iPhone on its "airplay-control" thread, the phone list learns on the main one):
         * without one lock the later write drops what the other just added.
         */
        private val LOCK = Any()
        private const val PREFS = "carlink_known_phones"
        private const val NAMES = "carlink_known_phone_names"
        private const val FACTS = "carlink_known_phone_facts"
        private const val PEERS = "carlink_known_phone_peers"
        private const val MIGRATIONS = "carlink_known_phones_migrations"
        private const val KEY_UNPROVEN_ANDROID = "unproven_android_dropped"
        fun normalize(address: String): String = address.trim().uppercase(Locale.ROOT)
    }
}
