package com.andrerinas.openheadunit.connection

import android.app.Application
import com.andrerinas.openheadunit.aap.protocol.messages.Messages
import com.andrerinas.openheadunit.decoder.AudioDecoder
import com.andrerinas.openheadunit.decoder.VideoDecoder
import com.andrerinas.openheadunit.utils.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

// CarLink: exercise the real handshake entry point without a phone or TLS peer.
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
class CommManagerHandshakeTest {
    private fun manager(): CommManager {
        val context = RuntimeEnvironment.getApplication()
        val settings = Settings(context)
        return CommManager(context, settings, AudioDecoder(), VideoDecoder(settings))
    }

    @Test fun onlyOneCallerStartsOnAnOverlappingHandshake() = runBlocking {
        val manager = manager()
        val loopback = InetAddress.getLoopbackAddress()
        ServerSocket(0, 1, loopback).use { listener ->
            Socket(loopback, listener.localPort).use { car ->
                listener.accept().use { phone ->
                    manager.connect(car)
                    val start = CompletableDeferred<Unit>()
                    val first = async(Dispatchers.IO) { start.await(); manager.startHandshake() }
                    val second = async(Dispatchers.IO) { start.await(); manager.startHandshake() }
                    start.complete(Unit)
                    try {
                        withTimeout(5_000) {
                            select<Unit> {
                                first.onAwait { }
                                second.onAwait { }
                            }
                        }
                        assertTrue("only the duplicate caller returned", first.isCompleted xor second.isCompleted)
                        assertEquals(CommManager.ConnectionState.StartingTransport, manager.connectionState.value)

                        // Leave the winner waiting for its response. The peer should see one
                        // version request, not another transport writing to the same socket.
                        phone.soTimeout = 1_000
                        val expected = Messages.versionRequest
                        val input = DataInputStream(phone.getInputStream())
                        val packet = ByteArray(expected.size)
                        input.readFully(packet)
                        assertArrayEquals(expected, packet)
                        phone.soTimeout = 150
                        try {
                            fail("unexpected second write or closed socket: ${input.read()}")
                        } catch (_: SocketTimeoutException) {
                            // The original transport is still waiting for the peer.
                        }
                    } finally {
                        phone.shutdownOutput()
                    }
                    withTimeout(5_000) {
                        first.await()
                        second.await()
                        manager.awaitDisconnectComplete()
                    }
                    assertTrue(manager.connectionState.value is CommManager.ConnectionState.Disconnected)
                    assertTrue(car.isClosed)
                }
            }
        }
    }

    @Test fun disconnectedStartStillReportsTheOriginalError() = runBlocking {
        val manager = manager()
        manager.startHandshake()
        assertEquals(
            CommManager.ConnectionState.Error("Starting handshake without connection"),
            manager.connectionState.value
        )
    }
}
