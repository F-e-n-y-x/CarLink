package com.carlink.core.engine

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Removes the current Wi-Fi Direct group, if any, and waits (bounded) until it is gone. */
object WifiDirectReset {
    private const val TAG = "CarLink-P2P"
    private const val POLL_MILLIS = 100L

    /**
     * True when no group is left. Android reports the removal before the old interface is down (0.6 s on a
     * Galaxy Note20, WifiP2pGroupManager), and a start in between still finds the old group, so this waits
     * for it to be gone. Blocking: call off the main thread.
     */
    @SuppressLint("MissingPermission") // Nearby devices / location are granted from Home's permission card.
    fun removeGroup(context: Context, timeoutMillis: Long = 3_000): Boolean {
        val manager = context.getSystemService(WifiP2pManager::class.java) ?: return false
        val channel = runCatching { manager.initialize(context, Looper.getMainLooper(), null) }.getOrNull() ?: return false
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        try {
            var asked = false
            while (true) {
                val name = groupName(manager, channel, deadline) ?: return false
                if (name.isEmpty()) return true
                if (!asked) {
                    asked = true
                    Log.i(TAG, "removing leftover group $name")
                    if (!remove(manager, channel, deadline)) return false
                }
                if (System.nanoTime() >= deadline) return false
                Thread.sleep(POLL_MILLIS)
            }
        } finally {
            runCatching { channel.close() }
        }
    }

    /** The current group's name, "" for no group, null when Android does not answer in time. */
    @SuppressLint("MissingPermission")
    private fun groupName(manager: WifiP2pManager, channel: WifiP2pManager.Channel, deadline: Long): String? {
        val done = CountDownLatch(1)
        var name: String? = null
        val asked = runCatching {
            manager.requestGroupInfo(channel) { group ->
                name = if (group == null) "" else group.networkName ?: "(no name)"
                done.countDown()
            }
        }.isSuccess
        return if (asked && done.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) name else null
    }

    private fun remove(manager: WifiP2pManager, channel: WifiP2pManager.Channel, deadline: Long): Boolean {
        val done = CountDownLatch(1)
        var removed = false
        val asked = runCatching {
            manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { removed = true; done.countDown() }
                override fun onFailure(reason: Int) {
                    Log.w(TAG, "removeGroup failed: $reason")
                    done.countDown()
                }
            })
        }.isSuccess
        return asked && done.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS) && removed
    }
}
