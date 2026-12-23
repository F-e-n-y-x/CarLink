package com.carlink.core.detect

import com.carlink.core.core.PhoneKind
import java.util.UUID

/**
 * Where a fact came from, weakest first. A stronger source replaces a weaker one, never the other
 * way round ([PhoneFacts.merge]). For the phone's type the order is the precedence KindEvidence
 * applies: the driver's choice for this phone, a session, Bluetooth services, USB, a name, and last
 * a setup-wide assumption. Stored by name, so the order can change without a migration.
 */
enum class FactSource(val label: String) {
    /** Setup's "I use an iPhone / Android phone", applied to a phone that showed nothing yet: a default, not a choice for this phone. */
    ASSUMED("setup choice"),
    /** Read out of a device name ("Ayush's iPhone", "Ayush's S25 Ultra"): a guess. */
    NAME("name guess"),
    /** USB vendor ID, interfaces and strings of the plugged phone. */
    USB("USB"),
    /** Bluetooth service UUIDs the phone published (Android Auto's wireless service; iAP2 for Apple). */
    BLUETOOTH_UUID("Bluetooth services"),
    /** What the phone itself said in a CarPlay or Android Auto session (or that the session ran at all). */
    SESSION("phone's own report"),
    /** The driver picked the type for this phone (phones list, a failure's fix, Setup's question about it): it stays until they change it. */
    DRIVER("you chose"),
}

data class Fact<T>(val value: T, val source: FactSource)

/**
 * Everything CarLink has established about one phone, each field with its source. Built from several
 * places over time and combined with [merge]; a field is absent until some source supplies it.
 */
data class PhoneFacts(
    val kind: Fact<PhoneKind>? = null,
    val maker: Fact<String>? = null,
    /** The marketing name when the phone reports one, else the model code (iPhone13,1 / SM-S938B). */
    val model: Fact<String>? = null,
    val osVersion: Fact<String>? = null,
    val name: Fact<String>? = null,
    /** The kind the phone last ran a session as. Kept beside [kind]: the driver's choice replaces that one, not the fact that it worked here. */
    val session: PhoneKind? = kind?.takeIf { it.source == FactSource.SESSION }?.value,
) {
    /** [later] on top of this: each field takes the later value only when it is usable and not from a weaker source. */
    fun merge(later: PhoneFacts) = PhoneFacts(
        kind = pick(kind, later.kind) { it != PhoneKind.UNKNOWN },
        maker = pick(maker, later.maker) { it.isNotBlank() },
        model = pick(model, later.model) { it.isNotBlank() && !isGenericModel(it) },
        osVersion = pick(osVersion, later.osVersion) { it.isNotBlank() },
        name = pick(name, later.name) { !PhoneIdentity.isGeneric(it) },
        session = later.session ?: session,
    )

    /** The model as shown: "iPhone 12 mini" for Apple's code, the phone's own text otherwise. */
    fun modelLabel(): String? = model?.value?.let { PhoneIdentity.modelName(it) ?: it.takeUnless(APPLE_CODE::matches) }

    /** "iPhone 12 mini · iOS 26.5.2" or "SM-S938B", whatever is known; null when nothing is. */
    fun detail(): String? = listOfNotNull(modelLabel(), osVersion?.value).joinToString(" · ").ifEmpty { null }

    /** One line per known field for Diagnostics: "Model: iPhone 12 mini (phone's own report)". */
    fun lines(): List<String> = listOfNotNull(
        kind?.let { "Type: ${if (it.value == PhoneKind.IPHONE) "iPhone" else "Android phone"} (${it.source.label})" },
        session?.takeIf { kind?.source != FactSource.SESSION }?.let { "Has run: ${if (it == PhoneKind.IPHONE) "CarPlay" else "Android Auto"}" },
        maker?.let { "Maker: ${it.value} (${it.source.label})" },
        model?.let { m -> modelLabel()?.let { "Model: $it (${m.source.label})" } ?: "Model: ${m.value} (${m.source.label}, not in the table yet)" },
        osVersion?.let { "System: ${it.value} (${it.source.label})" },
        name?.let { "Name: ${it.value} (${it.source.label})" },
    )

    fun encode(): String = listOf(kind?.let { Fact(it.value.name, it.source) }, maker, model, osVersion, name,
        session?.let { Fact(it.name, FactSource.SESSION) })
        .joinToString("\t") { f -> f?.let { "${it.source.name}:${it.value.replace('\t', ' ').trim()}" } ?: "" }

    companion object {
        private val APPLE_CODE = Regex("iPhone\\d+,\\d+") // an Apple model code we have no marketing name for yet

        private fun <T> pick(old: Fact<T>?, later: Fact<T>?, usable: (T) -> Boolean): Fact<T>? = when {
            later == null || !usable(later.value) -> old
            old == null || later.source.ordinal >= old.source.ordinal -> later
            else -> old
        }

        // "iPhone" or "Android" alone says nothing the type does not.
        private fun isGenericModel(model: String) = model.trim().lowercase() in setOf("iphone", "android", "android phone", "not_reported")

        /** [ranWirelessly]: a wireless session of that kind is on record for this phone (KnownPhones), for entries saved before [session]. */
        fun decode(line: String, ranWirelessly: (PhoneKind) -> Boolean = { false }): PhoneFacts {
            val parts = line.split('\t')
            fun fact(i: Int): Fact<String>? = parts.getOrNull(i)?.takeIf { it.isNotEmpty() }?.let { p ->
                val source = p.substringBefore(':').let { s -> FactSource.values().firstOrNull { it.name == s } } ?: return null
                Fact(p.substringAfter(':'), source)
            }
            fun kind(i: Int) = fact(i)?.let { f -> runCatching { PhoneKind.valueOf(f.value) }.getOrNull()?.let { Fact(it, f.source) } }
            val facts = PhoneFacts(kind = kind(0), maker = fact(1), model = fact(2), osVersion = fact(3), name = fact(4))
            if (parts.size > SESSION_FIELD) return facts.copy(session = kind(SESSION_FIELD)?.value)
            // Saved by a test build before [session] (stable releases up to 1.0.18 stored no facts at all). Those
            // also saved what a phone showed while pairing as a session's word, so a session has to show
            // otherwise: only one reports a maker (CarPlay), a model or a name with that source.
            val kind = facts.kind
            val ran = when (FactSource.SESSION) {
                facts.maker?.source -> PhoneKind.IPHONE
                facts.model?.source, facts.name?.source -> PhoneKind.ANDROID
                else -> kind?.value?.takeIf { kind.source == FactSource.SESSION && ranWirelessly(it) }
            }
            return facts.copy(session = ran,
                kind = if (ran == null && kind?.source == FactSource.SESSION) kind.copy(source = FactSource.BLUETOOTH_UUID) else kind)
        }

        private const val SESSION_FIELD = 5

        /** Bluetooth service UUIDs and the device name (a name is the phone's own text; as a type it is only a guess, KindEvidence). */
        fun fromBluetooth(name: String?, uuids: Set<UUID>): PhoneFacts {
            val kind = KindEvidence.fromServices(uuids)?.let { Fact(it, FactSource.BLUETOOTH_UUID) }
                ?: KindEvidence.fromClearName(name)?.let { Fact(it, FactSource.NAME) }
            // iAP2 without Android Auto's service: an Apple device, so the maker follows the UUID.
            val maker = if (kind?.value == PhoneKind.IPHONE && kind.source == FactSource.BLUETOOTH_UUID) Fact("Apple", FactSource.BLUETOOTH_UUID) else null
            return PhoneFacts(kind = kind, maker = maker, name = name?.trim()?.takeIf { it.isNotEmpty() }?.let { Fact(it, FactSource.NAME) })
        }

        /** USB ids and, when Android let us read them, the strings. In accessory mode every phone shows Google's id, so the id names no maker then. */
        fun fromUsb(device: PhoneClassifier.UsbDeviceInfo, manufacturer: String?): PhoneFacts {
            val kind = PhoneClassifier.classifyUsb(device).takeIf { it != PhoneKind.UNKNOWN }
            val maker = when {
                device.vendorId == PhoneClassifier.APPLE_VENDOR_ID -> "Apple"
                PhoneClassifier.isAccessoryMode(device) -> manufacturer
                else -> USB_MAKERS[device.vendorId] ?: manufacturer
            }?.takeIf { it.isNotBlank() }
            val product = device.productName?.trim()?.takeIf { p ->
                device.vendorId != PhoneClassifier.APPLE_VENDOR_ID && !p.contains("android", ignoreCase = true) &&
                    !p.equals(maker, ignoreCase = true)
            }
            return PhoneFacts(
                kind = kind?.let { Fact(it, FactSource.USB) },
                maker = maker?.let { Fact(it, FactSource.USB) },
                model = product?.let { Fact(it, FactSource.USB) },
            )
        }

        /** The CarPlay AirPlay SETUP: the phone's own name, model code and iOS version. */
        fun fromCarPlay(peer: PhonePeer) = PhoneFacts(
            kind = Fact(PhoneKind.IPHONE, FactSource.SESSION),
            maker = Fact("Apple", FactSource.SESSION),
            model = peer.model.takeIf { it.isNotBlank() }?.let { Fact(it, FactSource.SESSION) },
            osVersion = peer.osVersion.takeIf { it.isNotBlank() }?.let { Fact("iOS $it", FactSource.SESSION) },
            name = Fact(peer.name, FactSource.SESSION),
        )

        /** Android Auto's ServiceDiscoveryRequest: the phone's name and brand/model text (it carries no Android version). */
        fun fromAndroidAuto(phoneName: String?, phoneBrand: String?) = PhoneFacts(
            kind = Fact(PhoneKind.ANDROID, FactSource.SESSION),
            model = phoneBrand?.trim()?.takeIf { it.isNotEmpty() }?.let { Fact(it, FactSource.SESSION) },
            name = phoneName?.trim()?.takeIf { it.isNotEmpty() }?.let { Fact(it, FactSource.SESSION) },
        )

        /** Keep in step with [PhoneClassifier]'s phone-vendor list. */
        private val USB_MAKERS = mapOf(
            0x04E8 to "Samsung", 0x18D1 to "Google", 0x2717 to "Xiaomi", 0x2A70 to "OnePlus", 0x22D9 to "OPPO",
            0x2D95 to "vivo", 0x22B8 to "Motorola", 0x0FCE to "Sony", 0x12D1 to "Huawei",
        )
    }
}
