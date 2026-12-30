// CarLink: ported from open-headunit 21087973/754e6c01 (PR #1168, AGPL-3.0), connection/wifi/modes/
// nativeaa/zjsocket/ZjSocketHandshakeLink.kt (see docs/VENDOR_CHANGES.md). radioLabel and
// peerReportedPresent are left out, as for the other links (this HandshakeLink has neither).
package com.andrerinas.openheadunit.connection.zjsocket

import android.net.LocalSocket
import com.andrerinas.openheadunit.connection.HandshakeLink
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * A [HandshakeLink] over `/dev/socket/zj_bt_socket`: on Unisoc units with the ZJ daemon and no
 * 3152 listener, the daemon owns the module's RFCOMM server and passes the phone's byte stream
 * through this socket with no ZBT framing.
 */
class ZjSocketHandshakeLink(
    private val socket: LocalSocket,
    override val peerName: String? = null,
    override val peerAddress: String? = null,
) : HandshakeLink {

    override val input: InputStream by lazy { socket.inputStream }
    // CarLink (#154): watched, so the carrier redials at once after a broken pipe. Opened on first
    // use only; the carrier reads the watch after the socket is closed.
    val pipeWatch = LazyPipeWatch { socket.outputStream }
    override val output: OutputStream get() = pipeWatch.output

    /** False: android.bluetooth neither reaches nor owns the phone behind the daemon. */
    override val persistPeerForAutoStart: Boolean = false

    /** The daemon may open the socket before the phone's RFCOMM stream is up, so the opener is repeated. */
    override val retransmitsWhileSilent: Boolean = true

    override fun close() = ZjSocketConnector.close(socket)
}

/**
 * CarLink (#154): a [PipeWatchOutputStream] opened on first use. Reading [broke] never opens it, so
 * asking after the socket closed (LocalSocket.getOutputStream then throws) is safe.
 */
class LazyPipeWatch(open: () -> OutputStream) {
    private val stream = lazy { PipeWatchOutputStream(open()) }
    val output: OutputStream get() = stream.value
    val broke: Boolean get() = stream.isInitialized() && stream.value.broke
    /** A write went through before the pipe broke. */
    val wroteBeforeBreak: Boolean get() = stream.isInitialized() && stream.value.wrote
}

/** CarLink (#154): passes writes through and notes one that failed with a broken pipe ([ZjSocketPolicy.writeEndsAttempt]). */
class PipeWatchOutputStream(out: OutputStream) : FilterOutputStream(out) {
    @Volatile var broke = false
        private set
    /** A write that went through. */
    @Volatile var wrote = false
        private set

    override fun write(b: Int) = watch { out.write(b); wrote = true }
    override fun write(b: ByteArray, off: Int, len: Int) = watch { out.write(b, off, len); wrote = true }
    override fun flush() = watch { out.flush() }

    private inline fun watch(block: () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            if (ZjSocketPolicy.writeEndsAttempt(e.message)) broke = true
            throw e
        }
    }
}
