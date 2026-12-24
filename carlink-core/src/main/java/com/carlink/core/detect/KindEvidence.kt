package com.carlink.core.detect

import com.carlink.core.core.Engine
import com.carlink.core.core.PhoneKind
import java.util.UUID

/**
 * Decides whether a Bluetooth phone is an iPhone or an Android phone from everything known about it,
 * strongest source first ([FactSource]): the driver's own choice for this phone, then a session that
 * ran on it, then the Bluetooth services it publishes, then its name, then a setup-wide assumption.
 * Pure functions, so every rule is unit tested.
 *
 * Why this order (2026-12-23): a Galaxy S25 Ultra paired during setup took the setup's "I use an
 * iPhone" as if the driver had picked it for that phone, and every start then ran CarPlay against a
 * phone that has no iAP2 service. A weak signal (a name, a setup-wide choice) never overrides a
 * stronger one, and only the driver's own choice outranks a session.
 */
object KindEvidence {
    /** What the published services say: Android Auto's wireless service, else iAP2. */
    fun fromServices(uuids: Set<UUID>): PhoneKind? = when {
        // Only Android phones publish Android Auto's service. Any Android app can open an RFCOMM listener
        // with the iAP2 UUID, so with both present the Android Auto one is the proof.
        PhoneClassifier.ANDROID_AUTO_BLUETOOTH_UUID in uuids -> PhoneKind.ANDROID
        PhoneClassifier.IAP2_BLUETOOTH_UUID in uuids -> PhoneKind.IPHONE
        else -> null
    }

    private val IPHONE_NAME = Regex("""iphone|ipad""", RegexOption.IGNORE_CASE)
    private val ANDROID_NAME = Regex(
        """\b(galaxy|samsung|pixel|oneplus|xiaomi|redmi|poco|oppo|realme|vivo|iqoo|motorola|moto [a-z]\d*|huawei|honor|nokia|""" +
            """xperia|nothing phone|infinix|tecno|zenfone|rog phone|lenovo|meizu|nubia|fairphone|android)\b""" +
            // Samsung's model codes (SM-S938B) and Galaxy short names (S25 Ultra, A55, Z Fold6, Note 20).
            """|\bsm-[a-z]\d{3}|\b[samf]\d{2}(\s?(ultra|plus|fe|edge))?\b|\bz ?(fold|flip)\s?\d|\bnote\s?\d{1,2}\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Names nobody gives another phone: a whole model ("Galaxy S25", "Pixel 9", "S25 Ultra") or Samsung's
     * own code. A brand word or a bare code ("Honor", "Vivo", "BMW F30", "Audi A45") can be any phone's name.
     */
    private val ANDROID_MODEL = Regex(
        """\bsm-[a-z]\d{3}|\bgalaxy (([samfj]|note ?|tab [as])\d{1,2}|z ?(fold|flip) ?\d|note \d{1,2})|\bpixel \d|\bs2\d (ultra|fe)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The kind a name proves well enough to act on without asking: "iPhone", or a whole Android model.
     * An iPhone called "Honor" may send no iAP2 record either (#89, #90), so it would go to Android Auto
     * for good; such a hint ([fromName]) is only offered to the driver ([wrongType]).
     */
    fun fromClearName(name: String?): PhoneKind? =
        fromName(name)?.takeIf { it == PhoneKind.IPHONE || ANDROID_MODEL.containsMatchIn(name.orEmpty()) }

    /** What the device name hints at ("Ayush's S25", "Sara's iPhone"); null when it says nothing or both. */
    fun fromName(name: String?): PhoneKind? {
        val n = name?.trim().orEmpty()
        if (n.isEmpty()) return null
        val apple = IPHONE_NAME.containsMatchIn(n)
        val android = ANDROID_NAME.containsMatchIn(n)
        return when {
            apple && !android -> PhoneKind.IPHONE
            android && !apple -> PhoneKind.ANDROID
            else -> null
        }
    }

    /**
     * What a phone shows clearly enough to warn before the driver sets the other type: its services, or a
     * clear name when they say nothing. Null when the two disagree.
     */
    fun looksLike(name: String?, uuids: Set<UUID>): PhoneKind? {
        val services = fromServices(uuids) ?: return fromClearName(name)
        return services.takeUnless { it == PhoneKind.IPHONE && fromName(name) == PhoneKind.ANDROID }
    }

    /** What CarLink concluded and from what, for the log line and Diagnostics. */
    data class Decision(
        val kind: PhoneKind,
        /** The source the kind came from; null when nothing is known. */
        val source: FactSource?,
        val stored: Fact<PhoneKind>?,
        val services: PhoneKind?,
        val name: PhoneKind?,
        /** What an ambiguous name hints at ("Honor"); it decides nothing. */
        val hint: PhoneKind?,
        /** Bluetooth services were readable (an SDP answer is cached). */
        val servicesKnown: Boolean,
    ) {
        /** Two pieces of evidence disagree: worth a fresh look at the phone's services. */
        val contradicted: Boolean get() = listOfNotNull(stored?.value, services, name, hint).distinct().size > 1

        /** Weak enough that a fresh service record could still change it. */
        val weak: Boolean get() = source == null || source.ordinal <= FactSource.NAME.ordinal

        /** "ANDROID from Bluetooth services (stored IPHONE: setup choice; services ANDROID; name ANDROID)". */
        fun describe(): String = "$kind from ${source?.label ?: "nothing"} (" + listOf(
            "stored ${stored?.let { "${it.value}: ${it.source.label}" } ?: "none"}",
            "services ${services ?: if (servicesKnown) "neither" else "not read"}",
            "name ${name ?: hint?.let { "hints $it" } ?: "neutral"}",
        ).joinToString("; ") + (if (contradicted) "; contradicted" else "") + ")"
    }

    /** The phone's kind from what is stored about it ([stored]), its services and its name, strongest source first. */
    fun decide(stored: Fact<PhoneKind>?, name: String?, uuids: Set<UUID>): Decision {
        val services = fromServices(uuids)
        val byName = fromClearName(name)
        val candidates = listOfNotNull(
            services?.let { Fact(it, FactSource.BLUETOOTH_UUID) },
            byName?.let { Fact(it, FactSource.NAME) },
            stored?.takeIf { it.value != PhoneKind.UNKNOWN },
        )
        // Strongest source wins; at the same rank what the phone shows now beats what was stored (a renamed phone).
        val best = candidates.maxByOrNull { it.source.ordinal }
        return Decision(best?.value ?: PhoneKind.UNKNOWN, best?.source, stored, services, byName, fromName(name).takeIf { byName == null }, uuids.isNotEmpty())
    }

    /**
     * A wireless start of [engine] failed at the Bluetooth step and the phone may be the other kind.
     * [likely] is the kind the evidence points to. [strong]: a service record proves it, or a clear
     * name ([fromClearName]) and the missing service of [engine] agree, so one weak signal never decides. [explicit]: the
     * driver chose the current kind for this phone, so CarLink only offers the switch.
     */
    data class WrongType(val likely: PhoneKind, val strong: Boolean, val explicit: Boolean, val evidence: String) {
        /** Switch engines by itself: strong evidence against a type nobody chose for this phone. */
        val autoSwitch: Boolean get() = strong && !explicit
    }

    /**
     * Whether a Bluetooth failure of [engine] fits a phone of the other kind. Null when the phone is
     * proven to be [engine]'s kind ([ran]: the kind it ran a session as; USB said so, or its services do).
     */
    fun wrongType(engine: Engine, stored: Fact<PhoneKind>?, name: String?, uuids: Set<UUID>, ran: PhoneKind? = null): WrongType? {
        val expected = if (engine == Engine.CARPLAY) PhoneKind.IPHONE else PhoneKind.ANDROID
        val other = if (expected == PhoneKind.IPHONE) PhoneKind.ANDROID else PhoneKind.IPHONE
        if (ran == expected || stored?.value == expected && (stored.source == FactSource.SESSION || stored.source == FactSource.USB)) return null
        val services = fromServices(uuids)
        if (services == expected) return null
        val byName = fromName(name)
        // The service [engine] dials is missing from a readable record.
        val ownService = if (engine == Engine.CARPLAY) PhoneClassifier.IAP2_BLUETOOTH_UUID else PhoneClassifier.ANDROID_AUTO_BLUETOOTH_UUID
        val serviceMissing = uuids.isNotEmpty() && ownService !in uuids
        // A missing service alone says nothing (renamed iOS 27 iPhones sent no iAP2 record, #89, #90): it only backs up a name.
        if (services == null && byName != other) return null
        val signals = listOfNotNull(
            "services show ${if (other == PhoneKind.ANDROID) "Android Auto" else "iAP2"}".takeIf { services == other },
            "name looks like ${if (other == PhoneKind.ANDROID) "an Android phone" else "an iPhone"}".takeIf { byName == other },
            "no ${if (engine == Engine.CARPLAY) "iAP2" else "Android Auto"} service among ${uuids.size}".takeIf { serviceMissing },
        )
        val strong = when (services) {
            // Any Android app can publish iAP2's UUID, so next to an Android name it proves nothing.
            PhoneKind.IPHONE -> byName != PhoneKind.ANDROID
            PhoneKind.ANDROID -> true
            // The phone published this engine's service before: a record read badly now is no proof against it.
            else -> fromClearName(name) == other && serviceMissing && !(stored?.value == expected && stored.source == FactSource.BLUETOOTH_UUID)
        }
        return WrongType(other, strong, explicit = stored?.source == FactSource.DRIVER, evidence = signals.joinToString(", "))
    }
}
