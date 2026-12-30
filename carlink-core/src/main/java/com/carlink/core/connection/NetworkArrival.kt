package com.carlink.core.connection

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log

/**
 * Tells when a Wi-Fi or Ethernet network comes up or gets a new address: a start blocked because
 * the stereo's Ethernet had no address yet after a wake checks again then (#144).
 */
object NetworkArrival {
    private const val TAG = "CarLink-Network"

    /** Calls [changed] (on Android's connectivity thread) until the returned call stops watching. */
    fun watch(context: Context, changed: () -> Unit): () -> Unit {
        val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return {}
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = changed()
            // DHCP can hand out the address after the network is already up.
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = changed()
        }
        // A car's LAN or a phone's hotspot need not reach the internet.
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        try {
            connectivity.registerNetworkCallback(request, callback)
        } catch (e: RuntimeException) {
            Log.w(TAG, "could not watch networks", e)
            return {}
        }
        return { runCatching { connectivity.unregisterNetworkCallback(callback) } }
    }
}
