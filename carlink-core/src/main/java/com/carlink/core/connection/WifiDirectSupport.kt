package com.carlink.core.connection

import android.content.Context
import android.content.pm.PackageManager
import com.carlink.core.connection.aa.AaProtocol
import com.shilapi.xcertplay.orchestration.ConnectionFailureCause

/**
 * Whether this screen can run Wi-Fi Direct. Some stereos (Allwinner A133, #11) list Wi-Fi but
 * answer every `createGroup` with P2P_UNSUPPORTED; Automatic then skips Wi-Fi Direct
 * (WirelessPolicy) instead of retrying it forever. Cleared when Wi-Fi Direct connects. Also false
 * on a firmware whose system dies of Wi-Fi Direct (WifiDirectCrashGuard).
 */
object WifiDirectSupport {
    private const val KEY = "wifi_direct_unsupported"

    private fun prefs(context: Context) = context.getSharedPreferences("carlink_wifi_direct", Context.MODE_PRIVATE)

    fun supported(context: Context): Boolean = !missing(context) && !WifiDirectCrashGuard.blocks(context)

    /** This screen has no Wi-Fi Direct at all; not merely one whose firmware dies of it, where the driver may still pick it. */
    fun missing(context: Context): Boolean =
        !context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT) || prefs(context).getBoolean(KEY, false)

    /** CarPlay: DiPlay names the cause (its wording changed once); a busy or failed group has another cause or none. */
    fun noteFailure(context: Context, failure: CarPlayFailure?) {
        if (failure?.knownCause == ConnectionFailureCause.WIFI_DIRECT_UNSUPPORTED) noteUnsupported(context)
    }

    /** Android Auto: DiAuto's `WIFI_DIRECT_GROUP_FAILED` detail, "reason=P2P_UNSUPPORTED" (BUSY and ERROR can pass). */
    fun noteAndroidAutoGroupFailure(context: Context, detail: String?) {
        if (AaProtocol.parseDetail(detail)["reason"] == "P2P_UNSUPPORTED") noteUnsupported(context)
    }

    private fun noteUnsupported(context: Context) {
        if (!prefs(context).getBoolean(KEY, false)) {
            prefs(context).edit().putBoolean(KEY, true).apply()
            com.carlink.core.diagnostics.EventLog.add("CarLink", "this screen has no Wi-Fi Direct; Automatic skips it from now on")
        }
    }

    fun connected(context: Context) = prefs(context).edit().remove(KEY).apply()
}
