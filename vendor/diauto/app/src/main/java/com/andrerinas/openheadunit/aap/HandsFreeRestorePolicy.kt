// CarLink: not upstream (see docs/VENDOR_CHANGES.md).
package com.andrerinas.openheadunit.aap

import java.util.UUID

/**
 * Giving the phone's hands-free link back to this unit's own Bluetooth stack after a wake poke.
 *
 * A poke is a raw RFCOMM connection to the phone's hands-free (or headset) gateway record. The phone
 * has a single hands-free slot, so the unit's own hands-free client is dropped to make room
 * (measured: `HfpClientConnectionService` disconnects 4 ms after the poke's `connect()`), and when
 * the poke lets go nothing brings it back. The phone then shows this unit as connected for media
 * only ("no phone"), calls come out of the phone, and only a Bluetooth off/on on the phone repairs
 * it. A CS75 Plus 2023 with a Xiaomi 14T Pro showed exactly that on every Connect.
 *
 * So after a poke that reached the phone, on a unit whose own stack plays the hands-free role (it
 * advertises Hands-Free, so no stand-in record was published), this unit's hands-free client is
 * asked to connect to that phone again, unless it already has. Never during the handshake or a
 * handoff, which must not share the radio with a new connection, and never during a call.
 *
 * Pure and unit-tested; the Bluetooth calls live in `NativeAaHandshakeManager` and `BluetoothHelper`.
 */
object HandsFreeRestorePolicy {

    /** How long after the poke socket closed each reconnect attempt is made. */
    val ATTEMPT_DELAYS_MS: List<Long> = listOf(2_000L, 6_000L, 15_000L)

    /** How long an attempt waits for a handshake or handoff to finish before it is skipped. */
    const val BUSY_WAIT_MS = 30_000L

    /** How often that wait looks again. */
    const val BUSY_POLL_MS = 1_000L

    const val CONFIRMED_FAILURES_TO_PROTECT = 3
    const val PROTECTION_TTL_MS = 24L * 60 * 60 * 1000

    /**
     * Whether a poke that ended took a hands-free link this unit should get back.
     *
     * [slotTaken]: the poke's `connect()` succeeded. [touched]: the record it connected to.
     * [clientWasConnectedBeforePoke]: unreadable or disconnected client state is not evidence that
     * the poke took a link from this unit. [standingInForHfp]: this app published its own stand-in
     * record because the unit has no Hands-Free client to restore. [apple]: an iPhone is never poked.
     */
    fun shouldRestore(
        slotTaken: Boolean,
        touched: UUID?,
        clientWasConnectedBeforePoke: Boolean,
        standingInForHfp: Boolean,
        apple: Boolean,
    ): Boolean =
        slotTaken && clientWasConnectedBeforePoke && !standingInForHfp && !apple &&
            (touched == BluetoothWakePolicy.HFP_AG_UUID || touched == BluetoothWakePolicy.HSP_AG_UUID)

    /** This unit's hands-free client's link to the poked phone, as read from the client profile. */
    enum class ClientLink {
        CONNECTED,
        CONNECTING,
        DISCONNECTED,

        /** The hidden client profile would not answer on this ROM. */
        UNREADABLE;

        companion object {
            /** From `BluetoothProfile.getConnectionState`: 2 connected, 1 connecting, 0/3 not; null unreadable. */
            fun of(state: Int?): ClientLink = when (state) {
                null -> UNREADABLE
                2 -> CONNECTED
                1 -> CONNECTING
                else -> DISCONNECTED
            }
        }
    }

    enum class Action {
        /** The link is back: stop. */
        DONE,

        /** It is on its way: look again at the next attempt without asking. */
        WAIT,

        /** Ask this unit's hands-free client to connect to the phone. */
        CONNECT,

        /** Not now (handshake, handoff or a call): try at the next attempt. */
        DEFER,

        /** Scheduled attempts are spent; an unreadable client is retried at each scheduled attempt. */
        GIVE_UP,
    }

    /**
     * What attempt [attempt] (0-based) does. An unreadable client is asked at each scheduled
     * attempt: unreadable is not evidence that an earlier reconnect failed.
     */
    fun next(attempt: Int, link: ClientLink, busy: Boolean, callActive: Boolean): Action = when {
        link == ClientLink.CONNECTED -> Action.DONE
        attempt >= ATTEMPT_DELAYS_MS.size -> Action.GIVE_UP
        busy || callActive -> Action.DEFER
        link == ClientLink.CONNECTING -> Action.WAIT
        else -> Action.CONNECT
    }

    fun nextConfirmedFailures(current: Int, linkBack: Boolean?, protectionUntilMs: Long, nowMs: Long): Int {
        val fresh = if (protectionUntilMs > 0L && nowMs >= protectionUntilMs) 0 else current.coerceAtLeast(0)
        return when (linkBack) {
            true -> 0
            false -> fresh + 1
            null -> fresh
        }
    }

    fun nextProtectionUntil(currentUntilMs: Long, confirmedFailures: Int, linkBack: Boolean?, nowMs: Long): Long = when {
        linkBack == true -> 0L
        currentUntilMs > nowMs -> currentUntilMs
        linkBack == false && confirmedFailures >= CONFIRMED_FAILURES_TO_PROTECT -> nowMs + PROTECTION_TTL_MS
        else -> 0L
    }

    fun protectionActive(enabled: Boolean, confirmedFailures: Int, untilMs: Long, nowMs: Long): Boolean =
        enabled && confirmedFailures >= CONFIRMED_FAILURES_TO_PROTECT && untilMs > nowMs

    /** Only a disconnected link after an actual reconnect request confirms a failed restore. */
    fun confirmedOutcome(link: ClientLink, reconnectRequested: Boolean): Boolean? = when {
        link == ClientLink.CONNECTED -> true
        link == ClientLink.DISCONNECTED && reconnectRequested -> false
        else -> null
    }

    /**
     * Whether a wake poke may open the phone's hands-free (or headset) record, given what it would
     * cost. Where the unit publishes its own stand-in, the poke's link is the one this app serves
     * anyway. Elsewhere, once a restore has been seen to fail on this unit, a phone that already holds
     * any connection to the unit ([targetLink] connected or unreadable), or a unit whose own
     * hands-free link is up or unreadable, is not poked. A phone with no connection and no readable
     * hands-free link is still woken. Manual requests always retain the existing wake/escalation rules.
     */
    fun mayTakeSlot(
        standingInForHfp: Boolean,
        protectionEnabled: Boolean,
        confirmedFailures: Int,
        protectionUntilMs: Long,
        nowMs: Long,
        targetLink: BluetoothWakePolicy.TargetLink,
        handsFreeLink: BluetoothWakePolicy.HandsFreeLink,
        userAsked: Boolean,
    ): Boolean = standingInForHfp || userAsked || !protectionActive(
        protectionEnabled, confirmedFailures, protectionUntilMs, nowMs
    ) || (targetLink == BluetoothWakePolicy.TargetLink.ABSENT && handsFreeLink == BluetoothWakePolicy.HandsFreeLink.ABSENT)
}

