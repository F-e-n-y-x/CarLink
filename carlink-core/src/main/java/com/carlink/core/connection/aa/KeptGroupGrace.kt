package com.carlink.core.connection.aa

/**
 * Whether Android Auto's Wi-Fi Direct group is being kept for the grace period after a driver
 * Disconnect (":aa" process, one instance in [AaEngineMonitor]). A quick reconnect then needs no
 * re-join: removing the group always deauths the phone, and a phone holds off ~10 s before it joins
 * a network that just kicked it (tablet, 2026-12-01). Each arm gets a generation, so a timer left
 * over from an earlier arm cannot release a newer one.
 */
internal class KeptGroupGrace {
    private var generation = 0L
    private var armed = false

    @Synchronized fun arm(): Long { armed = true; return ++generation }

    /** The group is wanted again or released by someone else; true when a grace was running. */
    @Synchronized fun cancel(): Boolean { val was = armed; armed = false; generation++; return was }

    /** The timer for [generation] fired: true when it is still the live grace, which then ends. */
    @Synchronized fun expire(generation: Long): Boolean {
        if (!armed || generation != this.generation) return false
        armed = false
        return true
    }

    companion object {
        const val MILLIS = 30_000L
    }
}
