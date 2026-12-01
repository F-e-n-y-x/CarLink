package com.carlink.app.engine

/**
 * Which Android Auto engine toasts reach the driver. CarLink's Home shows the connection status,
 * so a toast is dropped unless the engine forces it (a dead end with no other explanation). The
 * engine's "disconnected: if using wireless AA, disable Switch between networks" hint is never
 * shown, even forced: it is about phone Wi-Fi settings, which is wrong advice on a USB session and
 * is covered by Home's own wireless help.
 */
internal object EngineToastFilter {
    fun shows(forced: Boolean, isWirelessDisconnectHint: Boolean): Boolean = forced && !isWirelessDisconnectHint
}
