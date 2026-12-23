package com.shilapi.xcertplay.network

// CarLink: new file, #175 (see docs/VENDOR_CHANGES.md).

import android.os.Build

/**
 * Gets the kernel's answers to the iPhone's wired connections back into the tunnel on an Android 7.1 whose netd
 * refuses the VPN's interface.
 *
 * On a PX3 (kernel 3.0.101) netd logs `failed to add interface tun0 to VPN netId 107` (EINVAL) for every wired
 * tunnel, so the tunnel gets neither routing rules nor routes of its own (`RouteController.cpp`,
 * `modifyVirtualNetwork`; `NetworkController::modifyRoute` then says "not assigned to any netId"). Android does not
 * tell the app: `establish()` succeeds, the iPhone's SYNs arrive, and the SYN-ACKs find no route. With
 * `ip -6 route add fe80::/64 dev tun0 table local_network`, which every unmarked socket may use (rule 17000), CarPlay
 * connected. Only root can add it. Binding the listener to the VPN's network cannot help, as that network has no
 * routes there, and its mark would even skip rule 17000.
 */
internal class WiredReplyRoute(private val ops: Ops) {
    interface Ops {
        fun nanoTime(): Long
        fun sleep(millis: Long)
        /** False once this attachment ended or was replaced. */
        fun current(): Boolean
        fun accepted(): Boolean
        fun connectionAttemptSince(nanos: Long): Boolean
        /** Adds the route as root; false when root is not allowed or the command failed. */
        fun addRootRoute(): Boolean
        fun log(line: String)
    }

    enum class Outcome { ENDED, ACCEPTED, NO_ATTEMPT, ROOT_ROUTE, UNANSWERED }

    /** Runs on its own thread. [rootRouteFirst]: an earlier attempt needed the root route, so add it at once. */
    fun run(rootRouteFirst: Boolean): Outcome {
        if (rootRouteFirst && ops.addRootRoute()) {
            ops.log("wired reply route: root route added at once (an earlier connection needed it)")
            return Outcome.ROOT_ROUTE
        }
        val since = ops.nanoTime()
        var firstAttempt: Long? = null
        while (ops.current()) {
            if (ops.accepted()) return Outcome.ACCEPTED
            val now = ops.nanoTime()
            if (firstAttempt == null && ops.connectionAttemptSince(since)) firstAttempt = now
            val attempt = firstAttempt
            if (attempt != null && now - attempt >= UNANSWERED_MILLIS * NANOS) {
                val added = ops.addRootRoute()
                ops.log("wired reply route: the iPhone's connection got no answer in $UNANSWERED_MILLIS ms; " +
                    if (added) "root route added" else "no root route (Root mode is off, or root refused)")
                return if (added) Outcome.ROOT_ROUTE else Outcome.UNANSWERED
            }
            if (attempt == null && now - since >= WATCH_MILLIS * NANOS) return Outcome.NO_ATTEMPT
            ops.sleep(POLL_MILLIS)
        }
        return Outcome.ENDED
    }

    companion object {
        /** A working unit answers within a few ms; the iPhone tries again after 1 s, which the route should be there for. */
        const val UNANSWERED_MILLIS = 500L
        const val WATCH_MILLIS = 30_000L
        const val POLL_MILLIS = 100L
        private const val NANOS = 1_000_000L

        /** Android 7.1 only, where this was seen; an unanswered SYN on later releases has other causes. */
        fun applies(sdkInt: Int): Boolean = sdkInt <= Build.VERSION_CODES.N_MR1
    }
}
