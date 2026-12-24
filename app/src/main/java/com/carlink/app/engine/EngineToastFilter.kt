package com.carlink.app.engine

import com.carlink.app.ui.home.HomeMessage

/**
 * Which Android Auto engine toasts reach the driver. CarLink's Home shows the connection status,
 * so a toast is dropped unless the engine forces it (a dead end with no other explanation). The
 * engine's "disconnected: if using wireless AA, disable Switch between networks" hint is never
 * shown, even forced: it is about phone Wi-Fi settings, which is wrong advice on a USB session and
 * is covered by Home's own wireless help. A forced toast CarLink has its own words for goes to
 * Home's notice box instead ([message]): the engine's words name DiAuto's settings.
 */
internal object EngineToastFilter {
    /** Home's message for the engine's [text], or null when it has none. [string]: the engine's texts by resource id. */
    fun message(text: String, string: (Int) -> String): HomeMessage? = when (text) {
        string(com.andrerinas.openheadunit.R.string.native_aa_wake_stood_down) -> HomeMessage.PHONE_BLUETOOTH_AGAIN
        string(com.andrerinas.openheadunit.R.string.hotspot_config_unreadable_toast) -> HomeMessage.HOTSPOT_UNREADABLE
        else -> null
    }

    fun shows(forced: Boolean, isWirelessDisconnectHint: Boolean): Boolean = forced && !isWirelessDisconnectHint
}
