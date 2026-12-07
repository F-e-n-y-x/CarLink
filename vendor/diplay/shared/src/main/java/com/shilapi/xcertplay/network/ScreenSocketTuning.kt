package com.shilapi.xcertplay.network

import com.shilapi.xcertplay.media.HostPerf
import java.net.ServerSocket
import java.net.Socket

/**
 * CarLink: new file. Experiment `cp-screen-socket`: TCP_NODELAY, a receive buffer of at least [MIN_RCVBUF]
 * and IP_TOS [TOS] (the video class) on the screen socket, and a `PERF cp-screen-socket` line with what the
 * kernel granted. Off, nothing here runs and the socket keeps the system's defaults.
 *
 * The receive buffer is only raised when the system's value is below the minimum: setting it turns the
 * kernel's receive autotuning off for that socket, so a larger default is left alone.
 */
object ScreenSocketTuning {
    const val MIN_RCVBUF = 176 * 1024
    const val TOS = 0x80

    fun enabled(): Boolean = HostPerf.isOn(HostPerf.SCREEN_SOCKET)

    /** The receive buffer to ask for given the [current] size, or null to leave it (and autotuning) alone. */
    fun wantedReceiveBuffer(current: Int): Int? = if (current < MIN_RCVBUF) MIN_RCVBUF else null

    fun format(where: String, before: Int, after: Int, noDelay: Boolean, tos: Int): String =
        "PERF cp-screen-socket $where rcvbuf-before=$before rcvbuf=$after requested=${wantedReceiveBuffer(before) ?: 0} " +
            "nodelay=$noDelay tos=$tos"

    /** On the listening socket before it binds, so accepted sockets start with the larger buffer. */
    fun tune(server: ServerSocket) {
        if (!enabled()) return
        runCatching {
            val before = server.receiveBufferSize
            wantedReceiveBuffer(before)?.let { server.receiveBufferSize = it }
            HostPerf.emit(format("listen", before, server.receiveBufferSize, false, 0))
        }
    }

    /** On the accepted socket; each setting is tried alone, and the line says what the kernel kept. */
    fun tune(socket: Socket) {
        if (!enabled()) return
        val before = runCatching { socket.receiveBufferSize }.getOrDefault(-1)
        runCatching { socket.tcpNoDelay = true }
        runCatching { wantedReceiveBuffer(before)?.let { socket.receiveBufferSize = it } }
        runCatching { socket.trafficClass = TOS }
        val after = runCatching { socket.receiveBufferSize }.getOrDefault(-1)
        val noDelay = runCatching { socket.tcpNoDelay }.getOrDefault(false)
        val tos = runCatching { socket.trafficClass }.getOrDefault(-1)
        HostPerf.emit(format("accepted", before, after, noDelay, tos))
    }
}
