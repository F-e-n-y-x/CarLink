package com.carlink.core.detect

/**
 * An Android phone that reaches Android Auto through the stereo's Bluetooth module, which never says its
 * Bluetooth address (#97: the ZJ module). It is stored under the make and model the phone itself reports,
 * which is the same over the cable and over Wi-Fi. Two phones of the same model share one entry.
 */
object ModulePhone {
    private const val PREFIX = "MODULE:"

    /** The storage key, or null when the phone reported no make and model. */
    fun key(brand: String?): String? =
        brand?.trim()?.takeIf { it.isNotEmpty() }?.let { KnownPhones.normalize(PREFIX + it) }

    /** True for such a key: it is not a Bluetooth address, so nothing may page or poke it. */
    fun isKey(address: String?): Boolean = address?.startsWith(PREFIX, ignoreCase = true) == true

    /** The phone the running Android Auto session reported: its key and name. Main process. */
    @Volatile var current: Pair<String, String>? = null
        internal set
}
