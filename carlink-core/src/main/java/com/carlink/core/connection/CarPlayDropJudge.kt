package com.carlink.core.connection

/**
 * An iPhone left the car's Wi-Fi Direct group and did not come back: did the signal fail (reconnect)
 * or did the driver leave (end the session)? Experiment `cp-signal-aware-drop`; pure.
 *
 * BYD's receiver reads the station's RSSI at that moment (below -77 dBm is "poor"). A normal app on
 * Android 10 cannot: `WifiP2pGroup.getClientList` gives devices without signal, `WifiManager.getRssi`
 * is the app's own station link, and Bluetooth RSSI exists only during a scan. [Evidence.rssiDbm]
 * stays null until a reader that was checked on a head unit feeds it. Until then the evidence CarLink
 * has is: Bluetooth still linked (the iPhone is near but its Wi-Fi failed or was switched off), and
 * Wi-Fi drop-outs earlier in the same session that came back (a link at the edge of its range).
 */
object CarPlayDropJudge {
    /** BYD's "poor network" line for a Wi-Fi station. */
    const val POOR_RSSI_DBM = -77

    data class Evidence(
        val bluetoothLinked: Boolean,
        /** Times the iPhone left the group earlier in this session and came back. */
        val dropouts: Int = 0,
        val rssiDbm: Int? = null,
    )

    data class Verdict(val weak: Boolean, val why: String)

    fun judge(e: Evidence): Verdict {
        e.rssiDbm?.let { rssi ->
            if (rssi <= POOR_RSSI_DBM) return Verdict(true, "poor signal $rssi dBm")
            if (e.bluetoothLinked) return Verdict(true, "Bluetooth still linked, signal $rssi dBm")
            return Verdict(false, "good signal $rssi dBm and Bluetooth gone")
        }
        if (e.bluetoothLinked) return Verdict(true, "Bluetooth still linked")
        if (e.dropouts >= 1) return Verdict(true, "Wi-Fi dropped out ${e.dropouts}x earlier in this session")
        return Verdict(false, "Wi-Fi and Bluetooth gone, no earlier drop-out, no signal reading")
    }
}
