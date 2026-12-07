package com.carlink.core.perf

/**
 * Every behaviour change in connection, audio or video ships behind a named experiment here until
 * field logs from real cars show it helps (docs/perf/LEDGER.md). An experiment is off by default,
 * gated by what the device can do (never by its make or model), switched per session on field
 * builds so one car compares both variants in the same conditions, and can switch itself off on a
 * device where it showed the symptom it was meant to fix (the kill switch; nothing reports a symptom
 * yet). A debug-build preference can force it either way; there is no driver-facing override.
 *
 * Pure Kotlin: the store is an interface, so the whole policy runs in host tests.
 */
enum class PerfVariant { CONTROL, TREATMENT }

/** A debug-build preference: AUTO follows the default, A/B and the kill switch. */
enum class PerfOverride { AUTO, ON, OFF }

/**
 * @param key stable name, written in logs and in the store; never rename a shipped one.
 * @param gate null when the experiment has no capability gate; else it returns null when this device
 *   can run the treatment, or why not ("API 29 < 30"). The device facts are read only for a gated one.
 * @param killThreshold symptoms in one treatment session that switch it off on this device.
 */
class PerfExperiment(
    val key: String,
    val summary: String,
    val defaultOn: Boolean = false,
    val killThreshold: Int = 1,
    val gate: ((PerfDeviceFacts) -> String?)? = null,
) {
    init {
        require(KEY.matches(key)) { "experiment key must be lower-kebab-case: $key" }
        require(killThreshold >= 1)
    }

    private companion object {
        val KEY = Regex("[a-z][a-z0-9-]{1,40}")
    }
}

/** What the registry decided for one experiment in one session, and why (logged on every PERF line). */
data class PerfDecision(val key: String, val variant: PerfVariant, val why: String) {
    val on: Boolean get() = variant == PerfVariant.TREATMENT

    /** `name=on(ab)`, `name=off(killed: decoder errors)`. */
    fun token(): String = "$key=${if (on) "on" else "off"}($why)"
}

/** One session's decisions, fixed for its whole length. */
data class PerfSession(val number: Long, val decisions: List<PerfDecision>) {
    fun isOn(key: String): Boolean = decisions.firstOrNull { it.key == key }?.on == true

    /** The keys that are on: what an engine's host hook receives. */
    fun onKeys(): Set<String> = decisions.filter { it.on }.map { it.key }.toSet()

    /** `exp=a=on(ab),b=off(gated: API 29 < 30)`, or `exp=none`. */
    fun token(): String = if (decisions.isEmpty()) "exp=none" else decisions.joinToString(",", "exp=") { it.token() }
}

/** Key-value persistence for [PerfExperiments] (SharedPreferences on the device, a map in tests). */
interface PerfStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
}

class PerfExperiments(
    val experiments: List<PerfExperiment>,
    private val store: PerfStore,
    /** Field builds alternate variants per session; normal builds use the default. */
    private val abTesting: Boolean,
    /** The build that runs; a kill recorded by an older build does not hold for a newer one. */
    private val buildCode: Int,
    private val log: (String) -> Unit = {},
) {
    init {
        require(experiments.map { it.key }.toSet().size == experiments.size) { "duplicate experiment keys" }
    }

    @Volatile var current: PerfSession? = null
        private set

    private val symptoms = HashMap<String, Int>()

    fun override(key: String): PerfOverride =
        store.getString(overrideKey(key))?.let { runCatching { PerfOverride.valueOf(it) }.getOrNull() } ?: PerfOverride.AUTO

    fun setOverride(key: String, value: PerfOverride) {
        experiment(key)
        store.putString(overrideKey(key), if (value == PerfOverride.AUTO) null else value.name)
        log("PERF exp override $key=${value.name.lowercase()}")
    }

    /** Why the kill switch turned [key] off on this device, or null. */
    fun killedBecause(key: String): String? {
        val raw = store.getString(killKey(key)) ?: return null
        val code = raw.substringBefore(':').toIntOrNull() ?: return null
        return if (code == buildCode) raw.substringAfter(':') else null
    }

    /** Clears every kill (the driver's "try again" in advanced settings). */
    fun reviveAll() {
        experiments.forEach { store.putString(killKey(it.key), null) }
        log("PERF exp revived all")
    }

    /** Decides every experiment for a new session; call once per session start. */
    fun startSession(facts: PerfDeviceFacts): PerfSession = startSession { facts }

    /** [facts] is called only when an experiment has a gate, so an ungated list never scans the codecs. */
    fun startSession(facts: () -> PerfDeviceFacts): PerfSession {
        val number = (store.getString(SESSION_KEY)?.toLongOrNull() ?: 0L) + 1
        store.putString(SESSION_KEY, number.toString())
        val session = PerfSession(number, experiments.map { decide(it, facts, number) })
        synchronized(symptoms) { symptoms.clear() }
        current = session
        log("PERF exp session=$number ${session.token()}")
        return session
    }

    /**
     * A symptom the experiment was meant to prevent (or a new one) happened in the current session.
     * Counted only while the treatment runs; at the threshold the experiment is off on this device
     * from the next session, until a newer build or [reviveAll]. A forced ON stays on.
     */
    fun reportSymptom(key: String, symptom: String) {
        val experiment = experiment(key)
        val decision = current?.decisions?.firstOrNull { it.key == key } ?: return
        if (!decision.on || decision.why == WHY_FORCED) return
        val count = synchronized(symptoms) { (symptoms[key] ?: 0).plus(1).also { symptoms[key] = it } }
        if (count == experiment.killThreshold && killedBecause(key) == null) {
            store.putString(killKey(key), "$buildCode:${clean(symptom)}")
            log("PERF exp killed $key after $count× ${clean(symptom)} (session ${current?.number})")
        }
    }

    internal fun decide(experiment: PerfExperiment, facts: () -> PerfDeviceFacts, session: Long): PerfDecision {
        val gated = experiment.gate?.invoke(facts())
        val forced = override(experiment.key)
        fun d(on: Boolean, why: String) = PerfDecision(experiment.key, if (on) PerfVariant.TREATMENT else PerfVariant.CONTROL, why)
        return when {
            gated != null -> d(false, "gated: $gated")
            forced == PerfOverride.ON -> d(true, WHY_FORCED)
            forced == PerfOverride.OFF -> d(false, WHY_FORCED)
            killedBecause(experiment.key) != null -> d(false, "killed: ${killedBecause(experiment.key)}")
            abTesting -> d(abTreatment(experiment.key, session), "ab")
            else -> d(experiment.defaultOn, "default")
        }
    }

    private fun experiment(key: String) = experiments.firstOrNull { it.key == key } ?: error("unknown experiment $key")

    companion object {
        const val WHY_FORCED = "forced"
        private const val SESSION_KEY = "perf.session"
        private fun overrideKey(key: String) = "perf.override.$key"
        private fun killKey(key: String) = "perf.killed.$key"
        private fun clean(text: String) = text.replace(Regex("[\\s,()=]+"), " ").trim().take(60)

        /**
         * Balanced and independent: sessions 2k and 2k+1 always get opposite variants (so a drive
         * with few sessions still sees both), and which one comes first is a hash of (k, key), so
         * two experiments are not locked in step with each other.
         */
        fun abTreatment(key: String, session: Long): Boolean {
            val pair = session / 2
            val first = mix(pair * -0x61c8864680b583ebL + key.hashCode()) and 1L == 1L
            return if (session % 2 == 0L) first else !first
        }

        private fun mix(value: Long): Long {
            var z = value
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            return z xor (z ushr 31)
        }
    }
}
