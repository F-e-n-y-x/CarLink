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

    /** The name on the box from the cable ("Xiaomi 13T Pro"); null for the stand-ins many phones report. */
    fun productName(product: String?): String? =
        product?.trim()?.takeIf { it.isNotEmpty() && !it.contains("android", ignoreCase = true) }

    /**
     * Whether a phone paired with Android's own Bluetooth, with its [bluetoothName] and the [model] it reported
     * in an earlier session, is the one that now reported [product], [name] and [brand]. Generic names say nothing.
     */
    fun isSame(bluetoothName: String?, model: String?, product: String?, name: String?, brand: String?): Boolean {
        fun same(a: String?, b: String?) =
            !PhoneIdentity.isGeneric(a) && a!!.trim().equals(b?.trim(), ignoreCase = true)
        return same(model, brand) || same(bluetoothName, product) || same(bluetoothName, name)
    }

    /** The phone the running Android Auto session reported: its key and name. Main process. */
    @Volatile var current: Pair<String, String>? = null
        internal set
}
