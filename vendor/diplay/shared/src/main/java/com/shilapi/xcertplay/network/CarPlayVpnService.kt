package com.shilapi.xcertplay.network

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import com.shilapi.xcertplay.airplay.AirPlayListenerIdentity
import com.shilapi.xcertplay.airplay.AirPlayTcpAccepted
import com.shilapi.xcertplay.airplay.isInternalAirPlayPeer
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.AirPlayMediaHandler
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.ControlBodyBudget
import com.shilapi.xcertplay.airplay.PairingStore
import com.shilapi.xcertplay.mfi.MfiAuthenticator
import com.shilapi.xcertplay.transport.NcmUsbBridge
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Hosts the AirPlay TCP listener for both NCM/VPN and local-only Wi-Fi transports.
 *
 * The wired path also owns the Android VPN tunnel and NCM IPv6 bridge. VPN consent is requested
 * with [prepare] before binding.
 */
class CarPlayVpnService : VpnService() {
    inner class LocalBinder : Binder() {
        val service: CarPlayVpnService get() = this@CarPlayVpnService
    }

    sealed class AttachResult {
        data object Started : AttachResult()
        data object AlreadyStarted : AttachResult()
        data class Failed(val message: String) : AttachResult()
    }

    private data class AirPlayAttachment(
        val address: InetAddress,
        val config: AirPlayConfig,
        val identity: AirPlayIdentity,
        val pairings: PairingStore,
        val mfi: MfiAuthenticator?,
        val listener: AirPlaySessionListener,
        val media: AirPlayMediaHandler,
        val additionalAddresses: List<InetAddress> = emptyList(),
        val listenerIdentity: AirPlayListenerIdentity? = null,
        val servedAddresses: List<InetAddress> = emptyList(),
    )

    private val binder = LocalBinder()
    private val active = AtomicBoolean(false)
    private val connectionLimits = AirPlayConnectionLimits() // CarLink: upstream PR #1130
    private val prePairWatchdog = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "airplay-pre-pair-watchdog").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    internal var controlBodyBudget = ControlBodyBudget.shared
    private val sessionsLock = Any()
    private val sessions = mutableSetOf<AirPlaySession>()
    @Volatile private var attachment: AirPlayAttachment? = null
    private var serverSocket: ServerSocket? = null
    private var additionalServers: List<ServerSocket> = emptyList()
    private var bridge: Ipv6NcmBridge? = null
    private var tun: ParcelFileDescriptor? = null
    private var attachGeneration = 0
    @Volatile private var tcpAccepted = false // CarLink: #175
    private var tunnelName: String? = null // CarLink: #175
    private var rootRouteTunnel: String? = null // CarLink: #175, the tunnel whose root route has to go again

    /** The exception chain behind the latest [AttachResult.Failed], for the diagnostic log. */
    @Volatile var lastAttachFailure: String? = null
        private set

    override fun onBind(intent: Intent?): IBinder = binder

    @Synchronized
    fun attach(
        ncm: NcmUsbBridge,
        linkLocal: String,
        hostMac: ByteArray,
        config: AirPlayConfig,
        identity: AirPlayIdentity,
        pairings: PairingStore,
        mfi: MfiAuthenticator?,
        listener: AirPlaySessionListener,
        media: AirPlayMediaHandler,
    ): AttachResult {
        if (active.get()) {
            Log.i(TAG, "replacing stale NCM/VPN attachment")
            releaseLocked()
        }
        active.set(true)
        val generation = ++attachGeneration
        return try {
            val address = InetAddress.getByName(linkLocal)
            if (address !is Inet6Address || !address.isLinkLocalAddress) {
                throw IllegalArgumentException("linkLocal must be a link-local IPv6 literal")
            }
            require(hostMac.size == 6) { "hostMac must be 6 bytes" }
            existingTunnelsLine(linkLocal, tunnelCandidates()).let { line -> // CarLink: #175
                Log.i(TAG, line)
                runCatching { listener.onDebugLog(line) }
            }

            val tunFd = Builder()
                .addAddress(linkLocal, LINK_PREFIX)
                .addRoute(LINK_LOCAL_ROUTE, LINK_PREFIX)
                .setSession(SESSION_NAME)
                .setMtu(TUN_MTU)
                .setBlocking(true)
                // An empty app list routes every UID through this VPN. Scope it before establish;
                // rejection must reach the existing attachment cleanup, never an unscoped retry.
                .addAllowedApplication(packageName)
                .establish()
                ?: throw IOException("VpnService.establish returned null")
            tun = tunFd

            val ipv6Bridge = Ipv6NcmBridge(ncm, tunFd, hostMac, address.address) { error ->
                onTransportError(generation, listener, error)
            }
            ipv6Bridge.start()
            bridge = ipv6Bridge

            startAirPlayServer(
                generation,
                AirPlayAttachment(scopedToTunnel(address, listener), config, identity, pairings, mfi, listener, media),
            )
            serverSocket?.localPort?.let { port -> // CarLink: #175
                startReplyRoute(generation, listener) { since -> ncm.connectionAttemptSince(port, since) }
            }
            AttachResult.Started
        } catch (error: Exception) {
            releaseLocked()
            lastAttachFailure = attachFailure(error)
            AttachResult.Failed(error.message ?: error.javaClass.simpleName)
        }
    }

    // CarLink: #175, see WiredReplyRoute. Caller holds this service's monitor.
    internal fun startReplyRoute(generation: Int, listener: AirPlaySessionListener, attemptSince: (Long) -> Boolean) {
        if (!WiredReplyRoute.applies(Build.VERSION.SDK_INT)) return
        val tunnel = tunnelName ?: return
        val ops = object : WiredReplyRoute.Ops {
            override fun nanoTime() = System.nanoTime()
            override fun sleep(millis: Long) = Thread.sleep(millis)
            override fun current() = synchronized(this@CarPlayVpnService) { generation == attachGeneration }
            override fun accepted() = tcpAccepted
            override fun connectionAttemptSince(nanos: Long) = attemptSince(nanos)
            override fun addRootRoute(): Boolean {
                val hook = rootReplyRoute ?: return false
                // One queue for add and remove, so an old tunnel's removal never undoes a new one's route. Only a
                // route that was added is removed: without Root mode nothing here ever starts su.
                val added = rootRouteQueue.submit<Boolean> {
                    if (!current() || !hook(tunnel, true)) return@submit false
                    val kept = synchronized(this@CarPlayVpnService) {
                        (generation == attachGeneration).also { if (it) rootRouteTunnel = tunnel }
                    }
                    if (!kept) hook(tunnel, false)
                    kept
                }
                return runCatching { added.get() }.getOrDefault(false).also { if (it) rootRouteNeeded = true }
            }
            override fun log(line: String) {
                Log.i(TAG, line)
                runCatching { listener.onDebugLog(line) }
            }
        }
        Thread({ runCatching { WiredReplyRoute(ops).run(rootRouteNeeded) } }, "wired-reply-route").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Starts the AirPlay listener on the local-only Wi-Fi AP address without establishing a VPN or
     * NCM bridge.
     */
    @Synchronized
    fun attachWireless(
        bindAddress: InetAddress,
        config: AirPlayConfig,
        identity: AirPlayIdentity,
        pairings: PairingStore,
        mfi: MfiAuthenticator?,
        listener: AirPlaySessionListener,
        media: AirPlayMediaHandler,
        additionalBindAddresses: List<InetAddress> = emptyList(),
        listenerIdentity: AirPlayListenerIdentity? = null,
    ): AttachResult {
        if (active.get()) {
            Log.i(TAG, "replacing stale local-only Wi-Fi attachment")
            releaseLocked()
        }
        active.set(true)
        val generation = ++attachGeneration
        return try {
            startAirPlayServer(
                generation,
                AirPlayAttachment(bindAddress, config, identity, pairings, mfi, listener, media,
                    additionalBindAddresses, listenerIdentity),
            )
            AttachResult.Started
        } catch (error: Exception) {
            releaseLocked()
            lastAttachFailure = attachFailure(error)
            AttachResult.Failed(error.message ?: error.javaClass.simpleName)
        }
    }

    /** Releases the active AirPlay listener and whichever VPN/NCM transport resources are active. */
    @Synchronized
    fun detach() {
        releaseLocked()
    }

    @Synchronized
    fun detachWireless(owner: AirPlayListenerIdentity) {
        if (attachment?.listenerIdentity === owner) releaseLocked()
    }

    fun isAttached(): Boolean = active.get() && attachment != null

    /** Port the AirPlay listener actually bound, which may differ from the configured port. */
    fun boundPort(): Int? = attachment?.config?.port

    /**
     * The requested addresses that have a listener, in request order. An address the kernel
     * refused is missing, and the caller must not publish it.
     */
    fun servedAddresses(): List<InetAddress> = attachment?.servedAddresses.orEmpty()

    override fun onDestroy() {
        detach()
        prePairWatchdog.shutdownNow()
        super.onDestroy()
    }

    /**
     * Linux rejects bind() to a link-local IPv6 address without a scope id (EINVAL). Android 8+
     * IoBridge.bind looks the scope up itself, but Android 7.x binds natively in
     * PlainSocketImpl.socketBind and never derives one, so the unscoped wired listener failed with
     * "Invalid argument". Scope it to the tunnel that owns the address on every version; when no
     * interface owns it, keep the unscoped address and the platform's own behavior.
     */
    private fun scopedToTunnel(address: Inet6Address, listener: AirPlaySessionListener): InetAddress {
        if (address.scopeId != 0) return address
        var interfaces = emptyList<TunnelCandidate>()
        repeat(TUN_LOOKUP_ATTEMPTS) { attempt ->
            if (attempt > 0) Thread.sleep(TUN_LOOKUP_DELAY_MILLIS)
            interfaces = tunnelCandidates()
            selectTunnelInterface(address, interfaces)?.let { owner ->
                tunnelName = owner.name // CarLink: #175
                runCatching { listener.onDebugLog("wired AirPlay listener scope iface=${owner.name} index=${owner.index}") }
                return Inet6Address.getByAddress(null, address.address, owner.index)
            }
        }
        val tunnels = interfaces.filter { it.name.startsWith("tun") }.joinToString(",") { it.name }.ifEmpty { "none" }
        runCatching { listener.onDebugLog("wired AirPlay listener scope iface=not_found tun=$tunnels; binding unscoped") }
        return address
    }

    private fun tunnelCandidates(): List<TunnelCandidate> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.let { Collections.list(it) }.orEmpty().map { networkInterface ->
            TunnelCandidate(networkInterface.name, networkInterface.index, Collections.list(networkInterface.inetAddresses))
        }
    }.getOrDefault(emptyList())

    private fun startAirPlayServer(
        generation: Int,
        replacement: AirPlayAttachment,
    ) {
        val listeners = if (replacement.additionalAddresses.isEmpty()) {
            AirPlayPortSelector.BoundListeners(
                listOf(AirPlayPortSelector.bind(replacement.address, replacement.config.port) { busy, bound ->
                    Log.w(TAG, "AirPlay port $busy is in use; listening on $bound instead")
                }),
                listOf(replacement.address),
                emptyList(),
            )
        } else {
            AirPlayPortSelector.bindAll(listOf(replacement.address) + replacement.additionalAddresses,
                replacement.config.port) { busy, bound ->
                Log.w(TAG, "AirPlay port $busy is in use; listening on $bound instead")
            }
        }
        listeners.dropped.forEach { failure ->
            Log.w(TAG, "AirPlay listener not served: ${failure.message}")
            runCatching { replacement.listener.onDebugLog("airplay listener dropped ${failure.message}") }
        }
        val servers = listeners.servers
        val server = servers.first()
        attachment = replacement.copy(
            config = replacement.config.copy(port = server.localPort),
            servedAddresses = listeners.addresses,
        )
        serverSocket = server
        additionalServers = servers.drop(1)
        servers.forEach { bound ->
            runCatching { replacement.listener.onDebugLog(
                "airplay listener ready family=${if (bound.inetAddress is Inet6Address) "IPv6" else "IPv4"} port=${bound.localPort}",
            ) }
            Thread(
                { acceptLoop(generation, bound) },
                "airplay-accept",
            ).apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun acceptLoop(
        generation: Int,
        server: ServerSocket,
    ) {
        try {
            while (active.get()) {
                val socket: Socket = server.accept()
                if (!handleAccepted(generation, server, socket, System.nanoTime())) return // CarLink: upstream PR #1130
            }
        } catch (error: IOException) {
            if (active.get()) {
                attachment?.listener?.let { onTransportError(generation, it, error) }
            }
        }
    }

    /** Returns false when the listener is stale and the accept loop must stop. */
    internal fun handleAccepted( // CarLink: upstream PR #1130
        generation: Int,
        server: ServerSocket,
        socket: Socket,
        acceptedAtNanos: Long,
    ): Boolean {
        var heldSlot: AirPlayConnectionLimits.Slot? = null
        var startedSession: AirPlaySession? = null
        try {
            val slot = connectionLimits.tryAcquire(socket.inetAddress) { runCatching { socket.close() } }
            if (slot == null) {
                Log.w(TAG, "airplay connection from ${socket.remoteSocketAddress} refused: connection limit")
                socket.close()
                return true
            }
            heldSlot = slot
            Log.i(TAG, "airplay connection accepted from ${socket.remoteSocketAddress}")
            try {
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.setSoLinger(true, 0)
            } catch (_: SocketException) {
                // The peer reset the socket, or a limit eviction closed it; one bad socket must not end the loop.
                connectionLimits.release(slot)
                socket.close()
                return true
            }
            val watchdog = AtomicReference<ScheduledFuture<*>?>()
            val ended = AtomicBoolean()
            val session = synchronized(this) {
                if (!active.get() || generation != attachGeneration ||
                    (serverSocket !== server && additionalServers.none { it === server })) {
                    socket.close()
                    connectionLimits.release(slot)
                    return false
                }
                val current = attachment
                if (current == null) {
                    socket.close()
                    connectionLimits.release(slot)
                    return false
                }
                tcpAccepted = true // CarLink: #175, only here: a late accept of an ended attachment is not this one's
                val internalPeer = isInternalAirPlayPeer(socket.inetAddress, socket.localAddress)
                current.listenerIdentity?.let { owner ->
                    current.listener.onTcpAccepted(AirPlayTcpAccepted(
                        owner, internalPeer, acceptedAtNanos,
                    ))
                }
                runCatching { current.listener.onDebugLog(
                    "airplay TCP accepted family=${if (socket.inetAddress is Inet6Address) "IPv6" else "IPv4"}",
                ) }
                AirPlaySession(
                    socket = socket,
                    config = current.config,
                    identity = current.identity,
                    pairings = current.pairings,
                    mfi = current.mfi,
                    listener = object : AirPlaySessionListener by current.listener {
                        override fun allowsLargeVideoResources(session: AirPlaySession): Boolean =
                            current.listener.allowsLargeVideoResources(session)

                        override fun onVideoResourceRejected(session: AirPlaySession, streamId: Long, reason: String, bodyBytes: Int) =
                            current.listener.onVideoResourceRejected(session, streamId, reason, bodyBytes)

                        override fun onSessionActive(session: AirPlaySession) {
                            if (current.listenerIdentity == null || !internalPeer) current.listener.onSessionActive(session)
                        }

                        override fun onRemoteControlMessage(
                            session: AirPlaySession,
                            streamId: Long,
                            message: Map<String, Any?>,
                        ) {
                            current.listener.onRemoteControlMessage(session, streamId, message)
                        }

                        override fun onVideoPlaybackUiRequested(session: AirPlaySession) {
                            current.listener.onVideoPlaybackUiRequested(session)
                        }

                        override fun onSessionEnded(session: AirPlaySession) {
                            connectionLimits.release(slot)
                            ended.set(true)
                            watchdog.get()?.cancel(false)
                            removeSession(session)
                            if (current.listenerIdentity == null || !internalPeer) current.listener.onSessionEnded(session)
                        }
                    },
                    media = current.media,
                ).also { created ->
                    created.controlBodyBudget = controlBodyBudget
                    startedSession = created
                    slot.verified = { created.controllerId != null }
                    addSession(created)
                }
            }
            val future = prePairWatchdog.schedule(
                { if (session.controllerId == null) session.close() },
                AirPlayConnectionLimits.PRE_PAIR_VERIFY_TIMEOUT_MILLIS,
                TimeUnit.MILLISECONDS,
            )
            watchdog.set(future)
            if (ended.get()) future.cancel(false)
            session.start()
            return true
        } catch (error: Exception) {
            // One bad connection must not end the accept thread: an uncaught exception there kills the process.
            Log.w(TAG, "airplay connection from ${socket.remoteSocketAddress} dropped: ${error.javaClass.simpleName}", error)
            runCatching { startedSession?.close() }
            runCatching { socket.close() }
            heldSlot?.let(connectionLimits::release)
            return true
        }
    }

    private fun addSession(session: AirPlaySession) {
        synchronized(sessionsLock) { sessions.add(session) }
    }

    private fun removeSession(session: AirPlaySession?) {
        if (session == null) return
        synchronized(sessionsLock) { sessions.remove(session) }
    }

    private fun closeSessionsLocked() {
        synchronized(sessionsLock) {
            sessions.toList().forEach { session ->
                try {
                    session.close()
                } catch (error: Exception) {
                    Log.w(TAG, "AirPlay session replacement failed", error)
                }
            }
            sessions.clear()
        }
    }

    private fun onTransportError(
        generation: Int,
        listener: AirPlaySessionListener,
        error: Throwable,
    ) {
        val message = error.message ?: error.javaClass.simpleName
        Log.e(TAG, "CarPlay transport stopped: $message", error)
        Thread(
            {
                val releasedGeneration = synchronized(this) {
                    if (generation != attachGeneration) return@Thread
                    releaseLocked()
                    attachGeneration
                }
                listener.onTransportError(message)
                synchronized(this) {
                    if (attachGeneration == releasedGeneration && !active.get()) stopSelf()
                }
            },
            "airplay-teardown",
        ).apply {
            isDaemon = true
            start()
        }
    }

    /** Caller must hold this service's monitor. Closes only resources active for this attachment. */
    private fun releaseLocked() {
        attachGeneration += 1
        active.set(false)
        attachment = null
        serverSocket?.close()
        serverSocket = null
        additionalServers.forEach { it.close() }
        additionalServers = emptyList()
        closeSessionsLocked()
        bridge?.close()
        bridge = null
        tun?.close()
        tun = null
        // CarLink: #175
        tcpAccepted = false
        tunnelName = null
        rootRouteTunnel?.let { tunnel -> rootReplyRoute?.let { hook -> rootRouteQueue.execute { runCatching { hook(tunnel, false) } } } }
        rootRouteTunnel = null
    }

    companion object {
        private const val TAG = "xcertplay-usb"
        private const val LINK_PREFIX = 64
        private const val LINK_LOCAL_ROUTE = "fe80::"
        private const val SESSION_NAME = "xcertplay CarPlay"
        private const val TUN_MTU = 1500
        private const val TUN_LOOKUP_ATTEMPTS = 10
        private const val TUN_LOOKUP_DELAY_MILLIS = 50L

        /**
         * CarLink: #175. The host adds (true) or removes (false) `fe80::/64 dev <tunnel> table local_network` as root;
         * returns whether it is done, false where the driver did not allow root. Null: never. Off the main thread.
         */
        @Volatile
        @JvmStatic
        var rootReplyRoute: ((tunnel: String, add: Boolean) -> Boolean)? = null
        @Volatile private var rootRouteNeeded = false
        private val rootRouteQueue by lazy {
            Executors.newSingleThreadExecutor { task -> Thread(task, "wired-root-route").apply { isDaemon = true } }
        }

        internal data class TunnelCandidate(val name: String, val index: Int, val addresses: List<InetAddress>)

        /**
         * Picks the interface that owns [address]. A tun interface wins when another interface
         * happens to carry the same link-local address.
         */
        internal fun selectTunnelInterface(address: Inet6Address, interfaces: List<TunnelCandidate>): TunnelCandidate? {
            val owners = interfaces.filter { candidate ->
                candidate.index > 0 && candidate.addresses.any { owned ->
                    owned is Inet6Address && owned.address.contentEquals(address.address)
                }
            }
            return owners.firstOrNull { it.name.startsWith("tun") } ?: owners.firstOrNull()
        }

        /**
         * CarLink: #175 — the tun interfaces left before a wired tunnel is established, marking those that still
         * carry the wired address. A leftover one means an earlier tunnel was never released.
         */
        internal fun existingTunnelsLine(linkLocal: String, interfaces: List<TunnelCandidate>): String {
            val wired = InetAddress.getByName(linkLocal).address
            val tunnels = interfaces.filter { it.name.startsWith("tun") }.joinToString(", ") { tunnel ->
                val owns = tunnel.addresses.any { owned ->
                    owned is Inet6Address && owned.address.contentEquals(wired)
                }
                "${tunnel.name}#${tunnel.index}" + if (owns) " has $linkLocal" else ""
            }.ifEmpty { "none" }
            return "wired tun before establish: $tunnels"
        }

        /** Returns the VPN consent intent, or null when consent is already granted. */
        fun prepare(context: Context): Intent? = VpnService.prepare(context)

        /**
         * Android 7.1 reported only "Invalid argument" when establish failed (#557); name the
         * exception chain and the frame that threw, so the rejected VPN setting can be identified.
         */
        internal fun attachFailure(error: Throwable): String {
            val chain = generateSequence(error) { it.cause }.take(4).joinToString(" <- ") { failure ->
                "${failure.javaClass.simpleName}: ${failure.message ?: "no message"}"
            }
            val origin = error.stackTrace.firstOrNull()
                ?.let { " at ${it.className.substringAfterLast('.')}.${it.methodName}" }.orEmpty()
            // A multi-address bind names each family's own failure (#1356).
            val addresses = error.suppressed.filterIsInstance<AirPlayPortSelector.AddressBindFailure>()
                .joinToString("; ") { it.message.orEmpty() }
            return chain + origin + if (addresses.isEmpty()) "" else " [$addresses]"
        }
    }
}
