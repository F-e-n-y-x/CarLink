package com.carlink.core.detect

import android.content.Context
import com.carlink.core.R
import com.carlink.core.core.PhoneKind

/** What an iPhone says about itself in a CarPlay session (AirPlay SETUP `name`, `model`, `osVersion`). */
data class PhonePeer(val name: String, val model: String, val osVersion: String) {
    /** "iPhone 12 mini · iOS 26.5.2", whatever part is known; null when neither is. */
    fun detail(): String? = listOfNotNull(PhoneIdentity.modelName(model), osVersion.takeIf { it.isNotBlank() }?.let { "iOS $it" })
        .joinToString(" · ").ifEmpty { null }
}

object PhoneIdentity {
    // Bluetooth and AirPlay name an unnamed iPhone "iPhone", then "iPhone (2)" for a second one.
    // Android Auto's discovery names an unnamed phone "Android".
    private val generic = Regex("(?i)(iPhone|Android( phone)?)( \\(\\d+\\))?")

    fun isGeneric(name: String?): Boolean = name.isNullOrBlank() || generic.matches(name.trim())

    /**
     * The name a phone without a known one goes by: "iPhone", "Samsung phone" when only its [maker] is known,
     * "Android phone". Data (requests, stored names and keys, logs, reports), so the same English word in every
     * language; a screen shows it through [shown].
     */
    fun unnamed(kind: PhoneKind, maker: String? = null): String = when {
        kind == PhoneKind.IPHONE -> "iPhone"
        maker != null -> "$maker phone"
        else -> "Android phone"
    }

    /** [name] as a screen shows it: a stand-in ([unnamed]) in the driver's language, any other name as it is. */
    fun shown(context: Context, name: String): String {
        val (_, base, maker, ending) = standIn.matchEntire(name)?.groupValues ?: return name
        val texts = context.resources
        return (if (base == "Android") texts.getString(R.string.carlink_core_phone_android)
            else texts.getString(R.string.carlink_core_phone_of_maker, maker)) + ending
    }

    /** With the address ending the phone list adds to equal names. Only makers known from USB: "My phone" is a name. */
    private val standIn = Regex("(Android|(${PhoneFacts.USB_MAKERS.values.joinToString("|") { "(?i:$it)" }})) phone( · ….{5})?")

    // shortcut: iPhone 7 to 17 only; an unlisted model falls back to "iPhone", extend with each new release.
    private val models = mapOf(
        "iPhone9,1" to "iPhone 7", "iPhone9,3" to "iPhone 7", "iPhone9,2" to "iPhone 7 Plus", "iPhone9,4" to "iPhone 7 Plus",
        "iPhone10,1" to "iPhone 8", "iPhone10,4" to "iPhone 8", "iPhone10,2" to "iPhone 8 Plus", "iPhone10,5" to "iPhone 8 Plus",
        "iPhone10,3" to "iPhone X", "iPhone10,6" to "iPhone X",
        "iPhone11,2" to "iPhone XS", "iPhone11,4" to "iPhone XS Max", "iPhone11,6" to "iPhone XS Max", "iPhone11,8" to "iPhone XR",
        "iPhone12,1" to "iPhone 11", "iPhone12,3" to "iPhone 11 Pro", "iPhone12,5" to "iPhone 11 Pro Max",
        "iPhone12,8" to "iPhone SE (2nd gen)",
        "iPhone13,1" to "iPhone 12 mini", "iPhone13,2" to "iPhone 12", "iPhone13,3" to "iPhone 12 Pro",
        "iPhone13,4" to "iPhone 12 Pro Max",
        "iPhone14,4" to "iPhone 13 mini", "iPhone14,5" to "iPhone 13", "iPhone14,2" to "iPhone 13 Pro",
        "iPhone14,3" to "iPhone 13 Pro Max", "iPhone14,6" to "iPhone SE (3rd gen)",
        "iPhone14,7" to "iPhone 14", "iPhone14,8" to "iPhone 14 Plus", "iPhone15,2" to "iPhone 14 Pro",
        "iPhone15,3" to "iPhone 14 Pro Max",
        "iPhone15,4" to "iPhone 15", "iPhone15,5" to "iPhone 15 Plus", "iPhone16,1" to "iPhone 15 Pro",
        "iPhone16,2" to "iPhone 15 Pro Max",
        "iPhone17,3" to "iPhone 16", "iPhone17,4" to "iPhone 16 Plus", "iPhone17,1" to "iPhone 16 Pro",
        "iPhone17,2" to "iPhone 16 Pro Max", "iPhone17,5" to "iPhone 16e",
        "iPhone18,3" to "iPhone 17", "iPhone18,1" to "iPhone 17 Pro", "iPhone18,2" to "iPhone 17 Pro Max",
        "iPhone18,4" to "iPhone Air",
    )

    fun modelName(identifier: String?): String? = models[identifier?.trim()]

    /** [name] as shown: kept unless generic and a session [peer] gave a better one. */
    fun label(name: String?, peer: PhonePeer?): String? =
        if (isGeneric(name) && peer != null) iPhoneName(peer.name, peer.model) else name

    /** The driver's own device name if it is not generic, else the model's name, else "iPhone". */
    fun iPhoneName(deviceName: String?, model: String?): String =
        deviceName?.trim()?.takeIf { !isGeneric(it) } ?: modelName(model) ?: "iPhone"
}
