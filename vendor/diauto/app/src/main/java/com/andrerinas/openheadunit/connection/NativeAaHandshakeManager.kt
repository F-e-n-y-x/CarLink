Warning: truncated output (original token count: 36996)
Total output lines: 2455

package com.andrerinas.openheadunit.connection

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.aap.BluetoothWakePolicy
import com.andrerinas.openheadunit.aap.HandsFreeRestorePolicy // CarLink
import com.andrerinas.openheadunit.aap.HandsFreeWakeEscalationPolicy
import com.andrerinas.openheadunit.aap.NativeAaWakeDamagePolicy
import com.andrerinas.openheadunit.aap.NativeCredentialsPolicy
import com.andrerinas.openheadunit.aap.NativeHandoffPolicy
import com.andrerinas.openheadunit.aap.NativeTransport
import com.andrerinas.openheadunit.aap.UnusableBssidAction
import com.andrerinas.openheadunit.aap.WppAction
import com.andrerinas.openheadunit.aap.WppEvent
import com.andrerinas.openheadunit.aap.WppFraming
import com.andrerinas.openheadunit.aap.WppHandshakeSession
import com.andrerinas.openheadunit.aap.WppMessageType
import com.andrerinas.openheadunit.aap.WppStage
import com.andrerinas.openheadunit.utils.BluetoothHelper
import com.andrerinas.openheadunit.aap.protocol.proto.Wireless
import com.andrerinas.openheadunit.utils.AppLog
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import android.os.Build
import android.os.SystemClock
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.util.*

/**
 * Manages the official Android Auto Wireless Bluetooth handshake.
 * This class implements the RFCOMM server protocol to exchange WiFi credentials with the phone.
 */
class NativeAaHandshakeManager(
    private val context: AapService,
    private val scope: CoroutineScope
) {
    companion object {
        private val AA_UUID = UUID.fromString("4de17a00-52cb-11e6-bdf4-0800200c9a66")
        private val HFP_UUID = UUID.fromString("0000111e-0000-1000-8000-00805f9b34fb")
        // The phone-wake targets, and the rules for when a poke may run at all, live in
        // BluetoothWakePolicy — one of those records is also the one a phone call rides on.

        /** How long to wait for this head unit's own WiFi network to come up before giving up on
         *  a handshake. P2P group creation is the slow case. */
        private const val CREDENTIALS_WAIT_MS = 60_000L
        /** CarLink (PR #1029): how often a held Bluetooth channel reports itself; the phone pings it once a second. */
        private const val HOLD_SUMMARY_INTERVAL_MS = 60_000L

        /** How long to wait for the AAP TCP port to be bound before giving up on a handshake. */
        private const val PORT_WAIT_MS = 3_000L

        /**
         * How long to wait for the port after asking for the server to be (re)started.
         *
         * Deliberately short. [awaitWirelessServerListening] delays without pumping the session's
         * inbound channel, so everything spent here is time the phone's keepalives go unserviced;
         * the bind's own retry budget is under two seconds, so this only has to cover it.
         */
        private const val PORT_ENSURE_MS = 4_000L

        /** Which of [allServiceNames] are secondary Bluetooth radios, i.e. not [primaryServiceName]
         *  (dual-Bluetooth-radio head units). Pure and unit-testable: identity is by system
         *  service name, not MAC address, since BluetoothAdapter.getAddress() returns the fixed
         *  placeholder "02:00:00:00:00:00" for any non-privileged app on every device since
         *  Android 6.0 (API 23), so every real adapter instance looks identical by address alone. */
        internal fun filterSecondaryServiceNames(
            primaryServiceName: String,
            allServiceNames: List<String>
        ): List<String> {
            val primary = primaryServiceName.ifEmpty { "bluetooth_manager" }
            return allServiceNames.filter { it != primary }.distinct()
        }

        /**
         * The one-line explanation to log and show when this unit's Bluetooth is an external
         * module, or null when it isn't. Kept here so the handshake manager and the settings
         * compatibility probe say exactly the same thing.
         */
        fun externalBtDiagnostic(): String? = BluetoothHelper.externalBtEvidence?.let { evidence ->
            "NativeAA: external Bluetooth module detected ($evidence) — the phone is bonded to " +
                "the head unit's own Bluetooth chip, not the one Android exposes, so nothing we " +
                "write over RFCOMM reaches it. Bluetooth-based wireless cannot work on this unit; " +
                "use USB, or one of the WiFi modes that does not need the Bluetooth handshake."
        }

        /**
         * Whether to run the Bluetooth route anyway on a unit [externalBtDiagnostic] flagged.
         *
         * A manually configured secondary Bluetooth service is the user telling us which radio to
         * use, having found one automatic enumeration missed. That is exactly the case the
         * detection cannot see, so it must not be the one case we refuse to try — the diagnostic
         * still goes in the log either way.
         */
        fun externalBtOverridden(context: Context): Boolean =
            com.andrerinas.openheadunit.App.provide(context)
                .settings.manualSecondaryBluetoothServiceName.isNotEmpty()

        fun checkCompatibility(context: Context): Boolean {
            externalBtDiagnostic()?.let {
                AppLog.w(it)
                if (!externalBtOverridden(context)) return false
                AppLog.w("NativeAA: continuing anyway — a secondary Bluetooth service is configured manually.")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.BLUETOOTH_CONNECT) 
                    != PackageManager.PERMISSION_GRANTED) {
                    AppLog.w("NativeAA: Compatibility Check skipped - Missing BLUETOOTH_CONNECT")
                    return false
                }
            }
            val adapter = BluetoothHelper.getBluetoothAdapter(context) ?: return false
            if (!adapter.isEnabled) return false
            return try {
                val socket = adapter.listenUsingRfcommWithServiceRecord("Compatibility Check", AA_UUID)
                socket.close()
                AppLog.i("NativeAA: Compatibility Check SUCCESS")
                true
            } catch (e: Exception) {
                AppLog.w("NativeAA: Compatibility Check FAILED: ${e.message}")
                false
            }
        }
    }

    private val settings = com.andrerinas.openheadunit.App.provide(context).settings
    private val commManager = com.andrerinas.openheadunit.App.provide(context).commManager
    private var aaServerSocket: BluetoothServerSocket? = null
    private var hfpServerSocket: BluetoothServerSocket? = null
    // Extra RFCOMM listeners opened on secondary Bluetooth radios (dual-Bluetooth head units).
    // Split by UUID so a successful handoff can close just the AA listeners (see
    // closeAaListeners()) without taking down the HFP ones too.
    private val extraAaServerSockets = java.util.Collections.synchronizedList(mutableListOf<BluetoothServerSocket>())
    private val extraHfpServerSockets = java.util.Collections.synchronizedList(mutableListOf<BluetoothServerSocket>())
    private var isRunning = false
    // Set by closeAaListeners() so the AA accept loops can tell "we closed this on purpose
    // after a successful handoff" apart from a real socket error, for logging only.
    @Volatile private var aaListenersClosedForSession = false
    // Set when an accept loop died under us rather than being closed: the car's Bluetooth bounced,
    // or its stack dropped the listeners when a phone was unpaired (#77). Separate from the flag
    // above because the two need opposite repairs and the manager is still running through both.
    @Volatile private var aaListenerLost = false
    @Volatile private var hfpListenerLost = false
    private var listenerReopenJob: Job? = null
    @Volatile private var listenerReopenAttempts = 0
    // Bumped by start() and stop(). An accept loop from before either must not report its closed
    // socket as a loss: initWifiMode() stops and starts this same manager back to back, and the
    // old loop's exception can arrive after the new listeners are already open.
    @Volatile private var listenerGeneration = 0
    private val listenerLock = Any()

    /**
     * The radio coming back is the event lost listeners are really waiting for once the reopen
     * attempts are spent, and nothing else in the app watches for it.
     */
    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(receiverContext: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) != BluetoothAdapter.STATE_ON) return
            val adapter = BluetoothHelper.getBluetoothAdapter(context) ?: return
            synchronized(listenerLock) {
                if (!isRunning || !(aaListenerLost || hfpListenerLost)) return
                listenerReopenAttempts = 0
                reopenLostListeners(adapter, "now this unit's Bluetooth is back on")
            }
        }
    }
    private var btStateReceiverRegistered = false
    // Whether the "already have a hands-free link, not poking" line has been said at info level for
    // the current run of skips. Cleared as soon as a poke does go ahead, so a later skip says so
    // again rather than hiding behind a line from minutes earlier.
    @Volatile private var handsFreeSkipLogged = false
    // CarLink (open-headunit c86332be): whether this app stands in for a primary radio with no
    // hands-free stack of its own. Answered once in start(); the poke needs the same answer the HFP
    // listener acted on, because driving a link from here would compete with a real stack.
    @Volatile private var standingInForHfp = false
    // CarLink (quick reconnect, QuickReconnectPolicy): the phone's channel is held for a live
    // session, and AapService asked to offer the network again on it after the session dropped.
    @Volatile private var holdingChannel = false
    @Volatile private var quickReconnectRequested = false

    /**
     * The credentials to hand the phone, as one value.
     *
     * Four separate fields were written by WifiDirectManager's delivery thread and read by the
     * handshake coroutine with no synchronisation, which allowed two failures. A read could see the
     * SSID and passphrase of one group beside the BSSID of another, and Gearhead joins with a
     * WifiNetworkSpecifier matching SSID *and* BSSID under a full mask, so it rejects the pair with
     * no clue as to why. And the null check and the `!!` that followed it were separate reads, so an
     * invalidate landing between them threw a KotlinNullPointerException that surfaced as
     * "Handshake error: null" and named nothing.
     *
     * One immutable snapshot behind one volatile reference: a reader gets all four fields from the
     * same group or none of them, and reads them once.
     */
    private data class WifiCredentials(
        val ssid: String,
        val psk: String,
        val ip: String,
        val bssid: String,
    )

    @Volatile
    private var credentials: WifiCredentials? = null
    private var pokeJob: Job? = null
    // Last (ssid, ip, bssid) triggerPoke() restarted for - dedupes redundant restarts when
    // WifiDirectManager redelivers the same credentials, which was starving the poke before it
    // could ever finish.
    private var lastPokeTriggerCredentials: Triple<String, String, String>? = null
    // elapsedRealtime() when handleHandshake() started, or 0 when no exchange is running; lets
    // WifiDirectManager's join watchdog know a real exchange is in progress.
    //
    // [BUG_FIX] A stamp rather than a boolean, because handleHandshake() cannot be relied on to
    // clear it: on stacks where closing the socket does not unblock the wait for Type 2, the
    // coroutine never reaches its finally. Seen as three failed handshakes and zero "BT Handshake
    // socket closed." lines, with the old boolean stuck true for the rest of the process. See
    // NativeHandoffPolicy.isHandshaking.
    @Volatile private var handshakeStartedAt = 0L
    // True for the duration of a single pokeDevice() attempt (its socket.connect() call itself
    // can fire an OS-level ACL_CONNECTED broadcast before any real handshake starts) - see
    // isAttemptInFlight().
    @Volatile private var pokeAttemptInFlight = false
    // elapsedRealtime() when the last WifiInfoResponse (Type 3) went out, or 0 when no handoff is
    // settling. The phone spends the next several seconds associating, doing WPS and getting a
    // DHCP lease; see isHandoffSettling() and NativeHandoffPolicy.
    @Volatile private var handoffSettlingSince = 0L
    // elapsedRealtime() when a phone was last handed the WiFi credentials, or 0 when none has been
    // since start(). Unlike handoffSettlingSince this is never cleared by the join finishing or
    // timing out: it answers "was this network ever offered to a phone", which is what tells a
    // group nobody joined apart from a group nobody was told about. See NativeJoinWatchdogPolicy.
    @Volatile private var lastCredentialsDeliveredAt = 0L
    // The socket of the handshake currently being served. Kept so a phone that gives up and
    // reconnects over Bluetooth during a settle supersedes the stale one instead of running a
    // second handleHandshake() alongside it.
    @Volatile private var activeHandshakeSocket: HandshakeLink? = null // CarLink: HandshakeLink seam
    // CarLink: the external module route's carrier while it runs (ExternalBtTransportPolicy).
    @Volatile private var moduleCarrier: ExternalModuleCarrier? = null
    // The coroutine serving [activeHandshakeSocket]. Closing a superseded handshake's socket only
    // ends it on stacks where close() interrupts a pending read; some do not, and it runs on for
    // minutes. Cancelling cannot break a blocking JNI read either, but it does end every real
    // suspension point in the handshake. Do both; whichever the stack honours wins.
    @Volatile private var activeHandshakeJob: Job? = null
    // Name of the primary Bluetooth radio we listen and poke on, captured in start(). A field
    // rather than a local so the diagnostic below can name the radio the phone is ignoring.
    @Volatile private var localRadioName: String = "?"
    // [BUG_FIX] How many wake pokes the phone has answered without ever opening the AA channel,
    // and whether it ever has. The pair exists because "poke succeeds, nothing comes back" makes a
    // broken unit's log identical to a healthy one waiting for the user, while the phone is in
    // fact reconnecting every 12 s to the unit's own OEM Bluetooth module, which advertises the
    // same service record. See NativeHandoffPolicy.shouldWarnPhoneNeverCallsBack.
    @Volatile private var pokesSinceLastAccept = 0
    @Volatile private var everAcceptedAaConnection = false
    // --- Waking a phone that already holds this unit's hands-free link. The rules are in
    // HandsFreeWakeEscalationPolicy and NativeAaWakeDamagePolicy; this is their bookkeeping. ---
    // When each phone's stand-down began. Outlives an escalated wake on purpose: it dates the
    // stand-down, so a second wake is spaced by the cooldown rather than by a fresh wait.
    private val handsFreeStandDownSince = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile private var escalatedWakes = 0
    @Volatile private var lastEscalatedWakeAt = 0L
    // Until when each phone is left unpoked after an escalated wake, so the link it took can return.
    private val escalationProbeUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var wakeProbeJob: Job? = null
    @Volatile private var escalationSpentLogged = false
    @Volatile private var standDownReachedThisArming = false
    @Volatile private var acceptedAaConnectionThisArming = false
    // Counts Android Auto connections accepted, so a caller can tell "the phone arrived since".
    @Volatile private var aaAcceptCount = 0
    // [BUG_FIX] Handshakes that timed out waiting for Type 2, back to back. Where close() does not
    // interrupt a pending read each one strands a Dispatchers.IO thread forever, so this bounds
    // how many we are willing to strand. See NativeHandoffPolicy.shouldServeHandshake.
    @Volatile private var consecutiveHandshakeFailures = 0
    // Whether the "not serving handshakes" warning has already been logged for the current
    // backoff, so a phone retrying every ~12 s does not repeat the long explanation each time.
    @Volatile private var loggedHandshakeBackoff = false

    /** CarLink: the system Location switch, which Android ties to reading the Wi-Fi Direct MAC (DA§1.3). */
    private fun locationEnabled(): Boolean = try {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) lm.isLocationEnabled
        else lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) ||
            lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
    } catch (e: Exception) { true }

    /** Polls until the AAP TCP port is bound, or [timeoutMs] passes. */
    private suspend fun awaitWirelessServerListening(timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            if (context.isWirelessServerListening()) return true
            if (SystemClock.elapsedRealtime() >= deadline) return false
            delay(250)
        }
    }

    /**
     * Updates the WiFi credentials that will be sent to the phone during the next handshake.
     */
    fun updateWifiCredentials(ssid: String, psk: String, ip: String, bssid: String) {
        AppLog.i("NativeAA: Credentials updated. SSID=$ssid, IP=$ip, BSSID=$bssid")
        credentials = WifiCredentials(ssid = ssid, psk = psk, ip = ip, bssid = bssid)
    }

    /** Clears cached credentials so an in-progress wait doesn't hand out stale ones for a group
     *  that's about to be torn down. */
    fun invalidateCredentials() {
        credentials = null
    }

    // isRunning alone isn't enough once closeAaListeners() can close the AA_UUID listener while
    // leaving the manager otherwise running (HFP stays up) — callers like AutoStartReceiver's
    // BT-reconnect re-arm need to know whether a connection can actually be accepted right now,
    // not just whether the manager was start()ed. See the "Re-arm on Bluetooth reconnect" fix
    // this restores the invariant for: isActive() must mean "genuinely able to accept," not
    // "believed to be running."
    // A listener that died is the third way to be running and unable to accept (#77).
    fun isActive(): Boolean =
        AaListenerRecoveryPolicy.canAccept(isRunning, aaListenersClosedForSession, aaListenerLost)

    /** elapsedRealtime() of the last credentials handed to a phone, or 0 if none since start(). */
    fun lastCredentialsDeliveredAtMs(): Long = lastCredentialsDeliveredAt

    fun isHandshakeInFlight(): Boolean =
        NativeHandoffPolicy.isHandshaking(handshakeStartedAt, SystemClock.elapsedRealtime())

    /**
     * True between delivering the WiFi credentials (Type 3) and the phone's TCP session actually
     * landing — the window in which it is still associating, doing WPS and getting a DHCP lease.
     *
     * [isHandshakeInFlight] deliberately goes false the instant Type 3 is written, because the
     * *credential exchange* is done at that point. The phone's work is not: measured joining the
     * group 0.73 s after Type 3 and still without an IP 2.4 s later. Anything that must not disturb
     * the phone mid-join — the wake poke, the BT auto-start re-arm, WifiDirectManager's join
     * watchdog — has to check this, not isHandshakeInFlight().
     */
    fun isHandoffSettling(): Boolean =
        NativeHandoffPolicy.isSettling(handoffSettlingSince, SystemClock.elapsedRealtime())

    // True while either a wake-up poke's socket.connect() or a real handshake is in progress, or
    // a delivered handoff is still settling. AutoStartReceiver's own poke can generate the
    // ACL_CONNECTED broadcast that re-triggers AapService's BT auto-start re-arm; callers
    // deciding whether it's safe to force-reinit should check this instead of isActive() alone.
    fun isAttemptInFlight(): Boolean = isHandshakeInFlight() || pokeAttemptInFlight || isHandoffSettling()

    /**
     * CarLink (quick reconnect): called by AapService when a wireless session dropped. True when the
     * held channel will offer the network again (Type 1 on the same socket), so the caller must not
     * stop this manager; false means nothing changed and the full re-arm runs as before.
     */
    fun beginQuickReconnect(userExit: Boolean): Boolean {
        if (!QuickReconnectPolicy.shouldTry(QuickReconnectPolicy.enabled(context), userExit,
                com.andrerinas.openheadunit.HostIntegration.usbOnlySession,
                holdingChannel && activeHandshakeSocket != null, credentials != null)) return false
        // Stamped now so the Bluetooth auto-start re-arm and the join watchdog see an exchange.
        handshakeStartedAt = SystemClock.elapsedRealtime()
        quickReconnectRequested = true
        com.andrerinas.openheadunit.HostIntegration.engineEvent(context,
            com.andrerinas.openheadunit.HostIntegration.EngineEvent.QUICK_RECONNECT, "result=started")
        return true
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (isRunning) return

        // Leave isRunning false, like the "adapter disabled" case below: isActive() callers must
        // see this as genuinely stopped. Nothing here is retryable, but a listener that was never
        // opened must not be reported as up.
        // CarLink: the route decision (ExternalBtTransportPolicy) replaces the blanket refusal.
        when (val route = ExternalBtTransportPolicy.routeFor(context)) {
            ExternalBtTransportPolicy.Route.ZBT, ExternalBtTransportPolicy.Route.BLINK,
            ExternalBtTransportPolicy.Route.ZJ_SOCKET -> return startOverModule(route)
            ExternalBtTransportPolicy.Route.BLOCKED -> { externalBtDiagnostic()?.let { AppLog.e(it) }; return }
            ExternalBtTransportPolicy.Route.NORMAL -> externalBtDiagnostic()?.let {
                AppLog.w("$it\nNativeAA: starting anyway — the host or a manual secondary Bluetooth service allows this unit's own Bluetooth.") // CarLink
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.BLUETOOTH_CONNECT) 
                != PackageManager.PERMISSION_GRANTED) {
                AppLog.e("NativeAA: Missing BLUETOOTH_CONNECT permission. Handshake server cannot start.")
                com.andrerinas.openheadunit.HostIntegration.engineEvent(context, // CarLink
                    com.andrerinas.openheadunit.HostIntegration.EngineEvent.BLUETOOTH_UNAVAILABLE, "cause=permission")
                return
            }
        }

        val adapter = BluetoothHelper.getBluetoothAdapter(context)
        if (adapter == null || !adap…24996 tokens truncated…
                    // until AapService stopped and restarted the manager), and restart the poke,
                    // which was cancelled once the credentials went out.
                    AppLog.w("NativeAA: No WiFi session within ${limit / 1000}s of delivering credentials — keeping the AA listener open and resuming the wake poke.")
                    com.andrerinas.openheadunit.HostIntegration.engineEvent(context, // CarLink
                        com.andrerinas.openheadunit.HostIntegration.EngineEvent.SETTLE_TIMEOUT, "seconds=${limit / 1000}")
                    feed(WppEvent.SettleTimeout)
                } else {
                    feed(WppEvent.StageTimeout)
                }
            }

            // Some Bluetooth stacks report the RFCOMM socket "connected" slightly before the
            // underlying channel is actually ready to carry data - writing immediately can be
            // silently dropped on such hardware (a known real class of RFCOMM race: see the
            // kernel's "Move pending packets from RFCOMM socket to TTY" fix for the same
            // symptom on the HFP profile). A short delay costs nothing against either side's
            // timeout budget (phone's own first-message timeout is ~12s, ours is 15s) but gives
            // a flaky chip a moment to settle before the one message that matters most.
            delay(300)

            // The version exchange opens the conversation, *before* the wait for credentials
            // rather than after it. The phone starts its own ~12 s first-message timer when it
            // opens this channel, and on a cold P2P group the credential wait alone can outlast
            // that — a head unit that has said nothing by then is a head unit that "is not
            // present" as far as Gearhead is concerned. Saying something first costs nothing and
            // buys the whole bring-up window.
            feed(WppEvent.SocketReady)

            // CarLink (ZbtRetransmitPolicy port): on the ZBT module the daemon owns the accept, so a
            // message sent before the phone's channel exists is dropped unseen; repeat the opener
            // until anything answers. Never on this unit's own radio (retransmitsWhileSilent false).
            fun resendOpener(send: () -> Unit, what: String) {
                val now = SystemClock.elapsedRealtime()
                if (!com.andrerinas.openheadunit.connection.zbt.ZbtRetransmitPolicy.shouldResend(
                        socket.retransmitsWhileSilent, session.messagesReceived > 0, lastOpenerSentAt, now)) return
                AppLog.i("NativeAA: [TX] repeating $what - the phone has answered nothing yet.")
                lastOpenerSentAt = now
                runCatching { send() }.onFailure { AppLog.w("NativeAA: [TX] the repeat of $what failed: ${it.message}") }
            }

            AppLog.i("NativeAA: Phone connected. Current credentials state: SSID=${credentials?.ssid ?: "<null>"}, IP=${credentials?.ip ?: "<null>"}")
            AppLog.i("NativeAA: Waiting for WiFi credentials to be ready (Max ${CREDENTIALS_WAIT_MS / 1000}s)...")

            // Wait for credentials (P2P group / hotspot bring-up can be slow), servicing the
            // phone's messages while we do: an early Type 2 or Type 5 lands here, not in the loop
            // below.
            val credentialsDeadline = SystemClock.elapsedRealtime() + CREDENTIALS_WAIT_MS
            var lastRefreshAt = SystemClock.elapsedRealtime()
            var lastProgressLogAt = SystemClock.elapsedRealtime()
            while (credentials == null && isRunning && isActive &&
                !session.isTerminal() && SystemClock.elapsedRealtime() < credentialsDeadline) {
                val now = SystemClock.elapsedRealtime()
                val waitedS = (CREDENTIALS_WAIT_MS - (credentialsDeadline - now)) / 1000
                if (now - lastRefreshAt >= 10_000) {
                    lastRefreshAt = now
                    AppLog.w("NativeAA: Still waiting for credentials after ${waitedS}s. Requesting WiFi refresh...")
                    context.triggerWifiDirectRefresh()
                } else if (now - lastProgressLogAt >= 5_000) {
                    lastProgressLogAt = now
                    AppLog.d("NativeAA: Still waiting... credentials=${credentials != null} (${waitedS}s)")
                }
                resendOpener({ sendWifiVersionRequest(output) }, "WifiVersionRequest (Type 4)") // CarLink
                tick(500)
            }

            // Read once. The check and the use used to be separate reads of four separate fields,
            // so an invalidate between them threw on the `!!` and reported "Handshake error: null".
            val snapshot = credentials
            if (snapshot == null) {
                AppLog.e("NativeAA: Handshake failed - No WiFi credentials available after ${CREDENTIALS_WAIT_MS / 1000}s wait.")
                abortedLocally = true
                feed(WppEvent.CredentialsUnavailable)
                return@withContext
            }

            credIp = snapshot.ip
            credSsid = snapshot.ssid
            credPsk = snapshot.psk
            credBssid = snapshot.bssid.uppercase()
            capturedNetwork = CredentialFreshnessPolicy.Network(credSsid, credPsk, credIp, credBssid) // CarLink

            // [FIX] Ensure BSSID is uppercase and not zeroed if possible
            if (!NativeCredentialsPolicy.isUsableBssid(credBssid)) {
                when (NativeCredentialsPolicy.onUnusableBssid(transport)) {
                    UnusableBssidAction.ABORT -> {
                        AppLog.e("NativeAA: BSSID is still masked/empty ($credBssid) at Type 3 time — phone WILL reject these credentials. Aborting handshake. PLEASE CHECK IF LOCATION (GPS) IS ENABLED ON THIS DEVICE!")
                        // Location is the usual cause and the one worth naming first, but it is not
                        // the only one: where this head unit is an ordinary phone rather than
                        // purpose-built hardware, every source in the chain is blocked by permission
                        // and no setting will unblock them. Say so, or the log sends the reader back
                        // to a location toggle that is already on.
                        AppLog.e("NativeAA: If location is already on, this device cannot read its own WiFi Direct MAC at all. Read it from the system (P2P device address) and set it as the static BSSID in Advanced settings.")
                        com.andrerinas.openheadunit.HostIntegration.engineEvent(context, // CarLink
                            com.andrerinas.openheadunit.HostIntegration.EngineEvent.BSSID_UNRESOLVED,
                            "location=${if (locationEnabled()) "on" else "off"}")
                        // Triggering a P2P refresh so the next attempt has a valid BSSID
                        context.triggerWifiDirectRefresh()
                        // Not fed to the session as CredentialsUnavailable: its failure reason
                        // would say the credentials never arrived, when in fact they arrived
                        // unusable, and the line above is the one the reporter needs to act on.
                        abortedLocally = true
                        return@withContext
                    }
                    UnusableBssidAction.SEND_WITH_EMPTY_BSSID -> {
                        // Sending is worth a try rather than expected to work — no implementation
                        // ships without a real BSSID, see NativeCredentialsPolicy. The point is that
                        // a refusal is a message we can explain; this line is the first to look at
                        // when one arrives.
                        AppLog.w("NativeAA: No usable BSSID for this access point — sending the credentials without one, which most phones refuse. Set a BSSID by hand in Advanced settings if the phone does not join.")
                        credBssid = ""
                        bssidOmitted = true
                    }
                }
            }

            // The port the credentials point at must be bound before they go out. The phone's next
            // move after Type 3 is to join the network and dial it; if nothing is listening it
            // gets a refusal, and the log reads as a perfect handshake followed by nothing at all.
            // Short wait rather than none: start() binds the port at service start, so being here
            // with it unbound means a genuine failure, not a race — but a session torn down and
            // rebuilt a moment ago can still be releasing it.
            if (!awaitWirelessServerListening(PORT_WAIT_MS)) {
                // Ask for a repair before giving up. A server that failed to bind once used to stay
                // dead for the life of the mode, because the only thing that rebuilt it was a full
                // mode re-initialisation - so this abort repeated every few seconds, forever, with
                // the phone woken each time and told nothing.
                if (!context.ensureWirelessServerListening("the Bluetooth handshake", PORT_ENSURE_MS)) {
                    AppLog.e("NativeAA: Handshake aborted — nothing is listening on port 5288 after ${PORT_WAIT_MS / 1000}s, and starting it here did not work either, so the phone would join the network and find no head unit. Restart the app if this persists.")
                    abortedLocally = true
                    feed(WppEvent.CredentialsUnavailable)
                    return@withContext
                }
                AppLog.i("NativeAA: port 5288 was not bound, and is now. Carrying on with the handshake.")
            }

            AppLog.i("NativeAA: Starting Handshake Exchange:")
            AppLog.i("  > Target SSID: $credSsid")
            AppLog.i("  > Target IP:   $credIp:5288")
            AppLog.i("  > BSSID:       $credBssid")

            feed(WppEvent.CredentialsReady)

            // Runs until the session finishes: the projection session lands, the phone reports
            // the join failed (Type 6), or a stage deadline expires.
            //
            // [BUG_FIX] The settle was once a flat delay(3000) before closing Bluetooth — a race,
            // not a grace period, since the phone needs however long it needs. Association has
            // been measured at 21 s on hardware where the 3 s close killed it dead. Wait for the
            // session, and where the phone reports its own progress, let it.
            while (isRunning && isActive && !session.isTerminal() && !credentialsWentStale) { // CarLink: stale
                if (session.stage == WppStage.AWAIT_INFO_REQUEST) { // CarLink
                    resendOpener({ sendWifiStartRequest(output, credIp, 5288) }, "WifiStartRequest (Type 1)")
                }
                tick(250)
                // CarLink (quick reconnect): a closed channel cannot carry the phone's Type 2.
                if (quickPending && readerClosed && session.stage == WppStage.AWAIT_INFO_REQUEST) {
                    AppLog.i("NativeAA: the phone closed the held Bluetooth channel during the quick reconnect.")
                    break
                }
            }

        } catch (e: Exception) {
            AppLog.e("NativeAA: Handshake error: ${e.message}", e)
        } finally {
            // Only clear the stamps if this handshake still owns them — a superseding handshake
            // has already taken over and set its own.
            // CarLink (quick reconnect): a re-offer that did not land falls back to the full re-arm,
            // unless the manager was stopped (user exit, service stop) or a session is up after all.
            var quickFallback = false
            if (activeHandshakeSocket === socket) {
                holdingChannel = false
                quickFallback = (quickPending || quickReconnectRequested) && isRunning &&
                    !(commManager.isConnected || commManager.connectionState.value is CommManager.ConnectionState.Connecting)
                quickReconnectRequested = false
                activeHandshakeSocket = null
                activeHandshakeJob = null
                handshakeStartedAt = 0L
                handoffSettlingSince = 0L
                // [BUG_FIX] Every silent ending counts, not just the timeout that used to
                // increment inline: a socket error, a swallowed write and a cancellation are one
                // failure from the outside, and each strands an unreclaimable IO thread.
                // Excludes our own pre-exchange aborts (no credentials, masked BSSID, USB already
                // up) — those repeat for as long as location services are off, and backing off
                // would bury the log line saying how to fix it.
                if (spokeToPhone && !abortedLocally && session.messagesReceived == 0) {
                    consecutiveHandshakeFailures++
                }
            }
            // Best effort only, exactly as before: on a stack where close() does not interrupt a
            // pending read this cannot end the reader — a blocking JNI read has no suspension
            // point to cancel at — so its thread is stranded from here on.
            readerJob?.cancel()
            inbound.close()
            try { socket.close() } catch (e: Exception) {}
            AppLog.i("NativeAA: BT Handshake socket closed.")
            if (quickFallback) { // CarLink (quick reconnect)
                AppLog.i("NativeAA: quick reconnect did not land; falling back to the full Bluetooth reconnect.")
                com.andrerinas.openheadunit.HostIntegration.engineEvent(context,
                    com.andrerinas.openheadunit.HostIntegration.EngineEvent.QUICK_RECONNECT, "result=fallback")
                context.rearmNativeAfterDrop()
            }
        }
    }

    /**
     * The status field of a message that carries one, or null when it has none, when the message
     * cannot be parsed, or when the type does not have one.
     *
     * Null is deliberately not a failure: [WppHandshakeSession] only ever treats a non-null,
     * non-zero status as the phone reporting trouble, so a message we fail to decode can never
     * abort a handshake that was going fine.
     */
    private fun parseStatus(msg: ProtobufMessage): Int? = try {
        when (msg.type) {
            WppMessageType.VERSION_RESPONSE ->
                Wireless.WifiVersionResponse.parseFrom(msg.payload).let { if (it.hasStatus()) it.status else null }
            WppMessageType.CONNECT_STATUS ->
                Wireless.WifiConnectStatus.parseFrom(msg.payload).let { if (it.hasStatus()) it.status else null }
            WppMessageType.START_RESPONSE ->
                Wireless.WifiStartResponse.parseFrom(msg.payload).let { if (it.hasStatus()) it.status else null }
            else -> null
        }
    } catch (e: Exception) {
        AppLog.d("NativeAA: Could not parse Type ${msg.type} payload (${msg.payload.size} bytes): ${e.message}")
        null
    }

    /** Says what a received message actually contained, where that is worth having in a log. */
    private fun logReceivedDetail(msg: ProtobufMessage) {
        try {
            when (msg.type) {
                WppMessageType.VERSION_RESPONSE -> {
                    val v = Wireless.WifiVersionResponse.parseFrom(msg.payload)
                    AppLog.i("NativeAA: [RX] WifiVersionResponse v${v.major}.${v.minor} status=${if (v.hasStatus()) v.status else "-"}")
                }
                WppMessageType.CONNECT_STATUS -> {
                    val s = Wireless.WifiConnectStatus.parseFrom(msg.payload)
                    AppLog.i("NativeAA: [RX] WifiConnectStatus status=${if (s.hasStatus()) s.status else "-"} (0 = the phone got onto our network)")
                }
                WppMessageType.START_RESPONSE -> {
                    val r = Wireless.WifiStartResponse.parseFrom(msg.payload)
                    AppLog.i("NativeAA: [RX] WifiStartResponse ip=${r.ipAddress} status=${if (r.hasStatus()) r.status else "-"}")
                }
            }
        } catch (e: Exception) {
            AppLog.d("NativeAA: Type ${msg.type} payload did not parse for logging: ${e.message}")
        }
    }

    private fun sendWifiStartRequest(output: OutputStream, ip: String, port: Int) {
        val request = Wireless.WifiStartRequest.newBuilder()
            .setIpAddress(ip)
            .setPort(port)
            .setStatus(0)
            .build()
        sendProtobuf(output, request.toByteArray(), WppMessageType.START_REQUEST)
    }

    /**
     * Declares our protocol version, opening the modern exchange. Real head units send this first
     * — the OEM ZLink app does — while aa-proxy-rs's own dongle does not, which is why it sits
     * behind [com.andrerinas.openheadunit.utils.Settings.nativeWifiVersionExchange].
     *
     * The version numbers are a guess and known to be one; see [WppHandshakeSession].
     */
    private fun sendWifiVersionRequest(output: OutputStream) {
        val request = Wireless.WifiVersionRequest.newBuilder()
            .setMajor(WppHandshakeSession.WPP_VERSION_MAJOR)
            .setMinor(WppHandshakeSession.WPP_VERSION_MINOR)
            .build()
        sendProtobuf(output, request.toByteArray(), WppMessageType.VERSION_REQUEST)
    }

    /**
     * Sends the credentials.
     *
     * All five fields go out every time, including an empty [bssid] where we have no real address:
     * the schema the other implementations use marks bssid, security_mode and access_point_type
     * `required`, and aa-proxy-rs sets an empty string on the one path where it has no MAC rather
     * than dropping the field. Omitting it risks a strict parser rejecting the whole message, which
     * would surface as silence rather than as the specific refusal an empty one produces.
     *
     * [transport] picks the access-point type: DYNAMIC for a hotspot, matching both reference
     * implementations, and STATIC for a WiFi Direct group as before.
     */
    private fun sendWifiSecurityResponse(
        output: OutputStream,
        ssid: String,
        key: String,
        bssid: String?,
        transport: NativeTransport
    ) {
        val response = Wireless.WifiInfoResponse.newBuilder()
            .setSsid(ssid)
            .setKey(key)
            .setSecurityMode(Wireless.SecurityMode.WPA2_PERSONAL)
            .setAccessPointType(
                if (transport != NativeTransport.WIFI_DIRECT) Wireless.AccessPointType.DYNAMIC
                else Wireless.AccessPointType.STATIC
            )
            .setBssid(bssid.orEmpty())
            .build()
        sendProtobuf(output, response.toByteArray(), WppMessageType.INFO_RESPONSE)
    }

    private fun sendProtobuf(output: OutputStream, data: ByteArray, type: Int, quiet: Boolean = false) {
        output.write(WppFraming.encodeFrame(data, type))
        output.flush()
        // Not "successfully delivered": write() and flush() returned, nothing more. A stack that
        // accepts the write and puts nothing on the air logs every send exactly like this, so the
        // old wording made a dead radio read as a textbook handshake. Proof is the phone's reply.
        // CarLink: [quiet] for the held channel's once-a-second ping answers (PR #1029 port).
        if (quiet) AppLog.d("NativeAA: [TX] Wrote TYPE $type (size ${data.size}) to Bluetooth")
        else AppLog.i("NativeAA: [TX] Wrote TYPE $type (size ${data.size}) to Bluetooth (write() returned; delivery unconfirmed)")
    }

    private fun readProtobuf(input: DataInputStream): ProtobufMessage {
        val header = ByteArray(WppFraming.HEADER_SIZE)
        input.readFully(header)
        val size = WppFraming.decodePayloadSize(header)
        val type = WppFraming.decodeType(header)
        val payload = if (size > 0) {
            val p = ByteArray(size)
            input.readFully(p)
            p
        } else ByteArray(0)
        return ProtobufMessage(type, payload)
    }

    data class ProtobufMessage(val type: Int, val payload: ByteArray)

    /** CarLink: run the handshake over the stereo's external Bluetooth module (ExternalBtTransportPolicy). */
    private fun startOverModule(route: ExternalBtTransportPolicy.Route) {
        isRunning = true
        aaListenersClosedForSession = false
        localRadioName = "external module ($route)"
        AppLog.i("NativeAA: external Bluetooth module route $route — the handshake goes over the stereo's module, not this unit's own radio.")
        val carrier = ExternalBtTransportPolicy.carrier(context, route, ExternalBtTransportPolicy.Hooks(
            serve = { link -> handleHandshake(link, localRadioName) },
            isRunning = { isRunning },
            isFinishedForSession = { aaListenersClosedForSession },
            isSessionConnected = { commManager.isConnected },
            isSettling = { isHandoffSettling() },
            isHandshakeInFlight = { isHandshakeInFlight() },
            mayServeHandshake = { NativeHandoffPolicy.shouldServeHandshake(consecutiveHandshakeFailures) },
            onPhoneEvidence = { resetHandshakeBackoff() },
        )) ?: return
        moduleCarrier = carrier
        carrier.requestWake()
        scope.launch(Dispatchers.IO + CoroutineName("NativeAa-ModuleCarrier")) {
            try {
                carrier.run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("NativeAA: [$route] carrier stopped unexpectedly: ${e.message}", e)
            }
        }
    }

    fun stop() {
        synchronized(listenerLock) {
            isRunning = false
            listenerGeneration++
            listenerReopenJob?.cancel()
            listenerReopenJob = null
            aaListenerLost = false
            hfpListenerLost = false
            listenerReopenAttempts = 0
        }
        unregisterBtStateReceiver()
        moduleCarrier?.close() // CarLink: unblocks the carrier's pump or reader
        moduleCarrier = null
        try { aaServerSocket?.close() } catch (e: Exception) {}
        try { hfpServerSocket?.close() } catch (e: Exception) {}
        synchronized(extraAaServerSockets) {
            extraAaServerSockets.forEach { try { it.close() } catch (e: Exception) {} }
            extraAaServerSockets.clear()
        }
        synchronized(extraHfpServerSockets) {
            extraHfpServerSockets.forEach { try { it.close() } catch (e: Exception) {} }
            extraHfpServerSockets.clear()
        }
        aaServerSocket = null
        hfpServerSocket = null
        standingInForHfp = false // CarLink (c86332be)
        credentials = null
        pokeJob?.cancel()
        pokeJob = null
        lastPokeTriggerCredentials = null
        // Neither a handshake nor a settle can outlive the manager: leaving these set would keep
        // isAttemptInFlight() true across a restart, blocking the very poke the next start()
        // needs.
        handshakeStartedAt = 0L
        handoffSettlingSince = 0L
        lastCredentialsDeliveredAt = 0L
        // Cancel before dropping the reference, for the same reason a supersede does: the socket
        // this manager just closed does not necessarily end the coroutine reading from it.
        activeHandshakeJob?.cancel()
        activeHandshakeJob = null
        activeHandshakeSocket = null
        // Only the per-attempt count resets: everAcceptedAaConnection is deliberately kept, so a
        // unit that has connected before is not warned just because the manager was re-armed.
        pokesSinceLastAccept = 0
        endWakeArming()
        // A mode change or a user exit is a fresh start, so the next start() serves handshakes
        // again rather than inheriting a backoff the user cannot see.
        resetHandshakeBackoff()
    }
}
