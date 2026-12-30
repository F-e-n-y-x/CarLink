package com.carlink.core.connection

import com.carlink.core.core.Engine
import com.carlink.core.detect.PhoneIdentity
import com.carlink.core.settings.WifiEnvironment
import com.shilapi.xcertplay.network.WifiStationWatch

/**
 * Whether the Wi-Fi this screen joined is the connecting phone's own hotspot. Same Wi-Fi tells the
 * phone to join that network, and no phone can join its own (#183).
 *
 * How far each sign goes:
 * - An iPhone's hotspot always uses 172.20.10.0/28, so the address tells an iPhone's or iPad's hotspot
 *   from everything else, but not whose it is. The name does (iOS names the hotspot after the phone),
 *   when the phone's Bluetooth name is its real one and not iOS's "iPhone".
 * - An Android hotspot has no address of its own since Android 11, and its default name is often the
 *   model's, which two phones can share. Android marks it metered, as it does some mobile routers.
 */
object PhoneHotspot {
    enum class Sign {
        NONE,
        /** It may be: only said after the phone failed to join. */
        MAYBE,
        /** It is: the start is stopped before the phone is sent to its own network. */
        CERTAIN,
    }

    fun sign(engine: Engine, phoneName: String?, wifi: WifiEnvironment): Sign {
        val ssid = wifi.joinedSsid ?: return Sign.NONE
        val iphoneRange = wifi.joinedAddress?.let(WifiStationWatch::iphoneHotspotRange)
        val named = !PhoneIdentity.isGeneric(phoneName) && sameName(phoneName, ssid)
        return when (engine) {
            Engine.CARPLAY -> when (iphoneRange) {
                true -> if (named) Sign.CERTAIN else Sign.MAYBE
                false -> Sign.NONE
                null -> if (named) Sign.MAYBE else Sign.NONE
            }
            Engine.ANDROID_AUTO -> when {
                iphoneRange == true -> Sign.NONE // an iPhone's hotspot: an Android phone can join it
                named || wifi.joinedMetered == true || oldAndroidRange(wifi.joinedAddress) -> Sign.MAYBE
                else -> Sign.NONE
            }
        }
    }

    /** 192.168.43.0/24, every Android hotspot's network up to Android 10. */
    private fun oldAndroidRange(address: java.net.InetAddress?): Boolean =
        address?.address?.let { it.size == 4 && it[0] == 192.toByte() && it[1] == 168.toByte() && it[2] == 43.toByte() } == true

    /** Two names a phone shows in different places: case, spaces and iOS's curly apostrophe aside. */
    fun sameName(a: String?, b: String?): Boolean {
        fun plain(name: String?) = name?.replace('’', '\'')?.trim()?.lowercase().orEmpty()
        return plain(a).isNotEmpty() && plain(a) == plain(b)
    }
}
