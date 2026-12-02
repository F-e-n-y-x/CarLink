package com.andrerinas.openheadunit.aap

import java.util.UUID

/**
 * Rules for the Native AA wake poke: which of the phone's Bluetooth records it may reach for, when
 * it may connect at all, and which stored MACs are worth keeping.
 *
 * The poke raises an ACL connection so the phone notices a wireless-capable head unit. It is
 * load-bearing — some units never connect without it — so nothing here switches it off. What the
 * rules decide is when a poke would cost more than it gains.
 *
 * Pure and unit-tested; the sockets live in `NativeAaHandshakeManager`.
 */
object BluetoothWakePolicy {

    /** CarLink: set by the host for each native wireless session. */
    const val PRESERVE_BLUETOOTH_LINKS_KEY = "carlink-preserve-bluetooth-links"

    /** Handsfree Profile — Audio Gateway. The phone's hands-free side; a call rides on this. */
    val HFP_AG_UUID: UUID = UUID.fromString("0000111f-0000-1000-8000-00805f9b34fb")

    /**
     * Headset Profile — Audio Gateway. Long stored under the name `A2DP_SOURCE_UUID`, which it never
     * was: A2DP Source is `0000110a`. Both values are confirmed against
     * nisargjhaveri/WirelessAndroidAutoDongle and mossyhub/openautolink.
     */
    val HSP_AG_UUID: UUID = UUID.fromString("00001112-0000-1000-8000-00805f9b34fb")

    /**
     * The records a poke tries, in order — openautolink's ConnectProfile fallback chain.
     *
     * Deliberately not a setting. A selectable HSP-AG-only mode was built and removed once the rig
     * measured a successful HSP-AG poke leaving this unit's hands-free link down for three minutes,
     * the same outcome as HFP-AG: a phone serves both records from one headset connection, so which
     * one is asked for was never the lever. [shouldPoke] is.
     */
    val POKE_TARGETS: List<UUID> = listOf(HFP_AG_UUID, HSP_AG_UUID)

    /**
     * Whether a hands-free service level connection can be opened over [uuid].
     *
     * Only Hands-Free. Headset speaks `AT+CKPD` and knows nothing of `BRSF` or `CIND`, so the walk
     * would answer every command with an error, reach a false "established" on those errors alone,
     * and then poll a channel that cannot answer it every two seconds.
     */
    // CarLink: ported from open-headunit c86332be.
    fun carriesServiceLevelConnection(uuid: UUID): Boolean = uuid == HFP_AG_UUID

    /** CarLink: iAP2 over Bluetooth, published only by Apple devices (as CarLink's PhoneClassifier). */
    val IAP2_UUID: UUID = UUID.fromString("00000000-deca-fade-deca-deafdecacafe")

    /**
     * CarLink: whether a paired device is an iPhone or iPad, by its cached iAP2 record or its name
     * (the same evidence CarLink's PhoneClassifier uses). An iPhone is CarPlay's, so Android Auto
     * never pokes it and never takes its hands-free link.
     */
    fun looksLikeApple(uuids: Collection<UUID>?, name: String?): Boolean {
        if (uuids.orEmpty().contains(IAP2_UUID)) return true
        val lower = name.orEmpty().lowercase(java.util.Locale.ROOT)
        return "iphone" in lower || "ipad" in lower
    }

    /**
     * CarLink: whether this app may complete the hands-free link a phone opened to the stand-in
     * record. Only for the phone this session pokes ([pokeTargets], which CarLink sets to exactly the
     * chosen phone; empty means DiAuto pokes every paired device, so any), and never for an Apple
     * device: a completed link routes that phone's calls to an app that cannot play them.
     */
    fun mayOpenHandsFreeFor(address: String?, pokeTargets: Collection<String>, apple: Boolean): Boolean =
        !apple && (pokeTargets.isEmpty() || pokeTargets.any { it.equals(address, ignoreCase = true) })

    /** Reader-facing name for a target, so a log says what was touched rather than a UUID. */
    fun profileName(uuid: UUID): String = when (uuid) {
        HFP_AG_UUID -> "HFP-AG"
        HSP_AG_UUID -> "HSP-AG"
        else -> uuid.toString()
    }

    /**
     * CarLink: whether a hands-free link in the *gateway* role (`BluetoothProfile.HEADSET`, this
     * unit acting as a phone) stands a poke to [pokedAddress] down.
     *
     * A poke connects to the phone's audio-gateway record, so it can only displace a link to that
     * phone. A tablet or phone used as the car display is a gateway to its own earbuds: counting
     * that link skipped every poke, and wireless Android Auto never started until the phone's
     * Bluetooth connected by itself. So the gateway role counts only when its peer is the poked
     * phone (the OEM stacks the upstream check was written for report the phone there). When the
     * peers cannot be read ([gatewayPeers] null) or the target is unknown, it counts, as upstream.
     * The client role (`HEADSET_CLIENT`) stays profile-wide: its per-device state is system-only.
     */
    fun gatewayLinkBlocksPoke(pokedAddress: String?, gatewayPeers: Collection<String>?): Boolean {
        if (pokedAddress == null || gatewayPeers == null) return true
        return gatewayPeers.any { it.equals(pokedAddress, ignoreCase = true) }
    }

    /** What this head unit's own Bluetooth stack says about its hands-free link. */
    enum class HandsFreeLink {
        /** A link is up. Poking would take the phone's slot away from it. */
        CONNECTED,

        /** No link. Nothing for a poke to displace. */
        ABSENT,

        /** The adapter would not say. Pokes anyway — see [shouldPoke]. */
        UNREADABLE;

        companion object {
            /** Maps [com.andrerinas.openheadunit.utils.BluetoothHelper.handsFreeLinkState]'s
             *  three-valued answer, so the null case is named rather than implied. */
            fun of(connected: Boolean?): HandsFreeLink = when (connected) {
                true -> CONNECTED
                false -> ABSENT
                null -> UNREADABLE
            }
        }
    }

    /**
     * Whether the wake poke may run, given what this head unit's own hands-free link is doing.
     *
     * Measured, not theorised: a poke that connects takes the phone's single hands-free slot and
     * this unit's own client is dropped to make room. `HfpClientConnectionService` logged its
     * disconnect from the same peer 4 ms after `socket.connect()` returned, and the link stayed down
     * eight minutes until a Bluetooth adapter cycle. The user sees a head unit reporting Bluetooth
     * disconnected while the phone reports it connected, and calls coming out of the phone.
     *
     * Skipping costs nothing, because a live hands-free link *is* the ACL connection a poke exists
     * to create. Units where the poke is load-bearing have no such link to read, so they keep
     * today's behaviour — as does [HandsFreeLink.UNREADABLE], since an adapter that will not report
     * its profiles must not silently disable a mechanism some units cannot connect without.
     */
    fun shouldPoke(handsFreeLink: HandsFreeLink): Boolean = handsFreeLink != HandsFreeLink.CONNECTED

    /** What the poke target's own connection to this unit reads as, from `BluetoothDevice.isConnected()`. */
    enum class TargetLink {
        CONNECTED,
        ABSENT,

        /** The hidden method is unreachable on this ROM. Never taken as absence. */
        UNREADABLE;

        companion object {
            fun of(connected: Boolean?): TargetLink = when (connected) {
                true -> CONNECTED
                false -> ABSENT
                null -> UNREADABLE
            }
        }
    }

    /**
     * CarLink: only positive evidence that both links are absent permits a raw wake.
     * A target connection can carry media without hands-free; unreadable cannot prove absence.
     */
    fun mayWakeWithoutTakingBluetoothLink(handsFreeLink: HandsFreeLink, targetLink: TargetLink): Boolean =
        handsFreeLink == HandsFreeLink.ABSENT && targetLink == TargetLink.ABSENT

    /** Why a poke went out, or did not, with a hands-free link in the picture. */
    enum class WakeReason {
        /** No hands-free link is known to be up, so there is nothing a poke could displace. */
        NO_LINK,

        /** The target holds no connection to this unit at all, so the link is another device's. */
        TARGET_ABSENT,

        /** The target is connected while a link is up; taken as its link. */
        TARGET_CONNECTED,

        /** The target's state could not be read while a link is up. */
        TARGET_UNREADABLE
    }

    data class WakeDecision(val poke: Boolean, val reason: WakeReason)

    /**
     * Whether the wake poke may run, and whose link a live hands-free link is taken to be.
     *
     * [shouldPoke] answers for the adapter, and the adapter cannot say whose link it holds. On a
     * unit with several paired phones that stood every poke down while *another* phone was on the
     * hands-free link, including the one the user had just picked with Connect (#59 has four paired
     * devices). The target's own connection tells the two apart: a phone with no connection to this
     * unit cannot be the one holding the link, so nothing of its is taken by waking it.
     *
     * Follows Open Headunit's `wakeDecision`, narrower in one place: a target that is absent is
     * woken only when the user asked for that phone ([userAsked]). The automatic loop runs every
     * 15 s, and paging an absent phone that often while somebody else's call or music is on the
     * link is a cost nobody asked for.
     */
    fun wakeDecision(handsFreeLink: HandsFreeLink, targetLink: TargetLink, userAsked: Boolean): WakeDecision = when {
        shouldPoke(handsFreeLink) -> WakeDecision(true, WakeReason.NO_LINK)
        targetLink == TargetLink.ABSENT -> WakeDecision(userAsked, WakeReason.TARGET_ABSENT)
        targetLink == TargetLink.CONNECTED -> WakeDecision(false, WakeReason.TARGET_CONNECTED)
        else -> WakeDecision(false, WakeReason.TARGET_UNREADABLE)
    }

    /** What one wake attempt did, rather than only whether the phone answered. */
    enum class WakeOutcome {
        /** A socket to the phone opened. */
        ANSWERED,

        /** Tried, and nothing answered. */
        NO_ANSWER,

        /** Opened nothing because of a hands-free link: it cost the phone nothing. */
        STOOD_DOWN,

        /** Opened nothing because the phone is not paired with this unit. */
        NOT_PAIRED
    }

    /** What a stored Auto Start MAC's pairing state read as, when the poke went looking for it. */
    enum class BondReading {
        /** Paired. Safe to poke. */
        BONDED,

        /** A positive not-paired answer, taken from a working adapter. */
        NOT_BONDED,

        /** Not a Bluetooth address at all, so it can never become valid. */
        MALFORMED,

        /** The adapter is off, or would not answer. Says nothing about the device. */
        UNREADABLE
    }

    /**
     * Whether a poke may open a socket to a device in this state.
     *
     * Only a confirmed pairing. A poke is a raw RFCOMM `connect()` to a device we assume already
     * trusts us; against an unpaired one the OS starts a new pairing negotiation as a side effect,
     * which the user sees as the head unit asking to pair every time the phone's radio comes back.
     *
     * Strict where [shouldForget] is lenient: refusing to poke costs a retry seconds later.
     */
    fun mayPoke(reading: BondReading): Boolean = reading == BondReading.BONDED

    /**
     * Whether a stored MAC should be dropped from the Auto Start list.
     *
     * Only on evidence the device is genuinely gone. **Never on [BondReading.UNREADABLE]** —
     * `getBondState()` answers "not bonded" when the Bluetooth service is merely unavailable, so
     * treating that as unpaired would delete the user's configured device on any poke round that
     * landed while the adapter was off. This head unit's Bluetooth is known to cycle itself, so that
     * window is reachable, and the deletion is written straight through to device-protected storage
     * where nothing would restore it.
     *
     * Lenient where [mayPoke] is strict: a MAC kept one round too long costs nothing, because
     * [mayPoke] will not poke it.
     */
    fun shouldForget(reading: BondReading): Boolean =
        reading == BondReading.NOT_BONDED || reading == BondReading.MALFORMED
}
