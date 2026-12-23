package com.shilapi.xcertplay.network

import com.shilapi.xcertplay.airplay.*
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** CarLink: #175, how the service adds the root route and takes it away again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], manifest = Config.NONE)
class WiredRootRouteServiceTest {
    private val service = Robolectric.buildService(CarPlayVpnService::class.java).create().get()
    private val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val lines = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val listener = object : AirPlaySessionListener { override fun onDebugLog(message: String) { lines += message } }

    @Before fun setUp() {
        needed(false)
        CarPlayVpnService.rootReplyRoute = { tunnel, add -> calls += "${if (add) "add" else "remove"} $tunnel"; true }
    }

    @After fun tearDown() {
        service.detach()
        CarPlayVpnService.rootReplyRoute = null
        needed(false)
    }

    private fun needed(value: Boolean) = ReflectionHelpers.setStaticField(CarPlayVpnService::class.java, "rootRouteNeeded", value)

    private fun generation(): Int = ReflectionHelpers.getField(service, "attachGeneration")

    /** A wired attachment on [tunnel] whose iPhone gets no answer. */
    private fun start(tunnel: String) {
        ReflectionHelpers.setField(service, "tunnelName", tunnel)
        synchronized(service) { service.startReplyRoute(generation(), listener) { true } }
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition()) { assertTrue("$what: $calls $lines", System.nanoTime() < deadline); Thread.sleep(10) }
    }

    /** Everything queued so far has run. */
    private fun drainQueue() {
        ReflectionHelpers.callInstanceMethod<ExecutorService>(
            ReflectionHelpers.getStaticField<Any>(CarPlayVpnService::class.java, "Companion"), "getRootRouteQueue")
            .submit {}.get(5, TimeUnit.SECONDS)
    }

    @Test fun theRouteIsAddedOnceAndRemovedOnDetach() {
        start("tun0")
        await("added") { lines.any { "root route added" in it } }
        assertEquals(listOf("add tun0"), calls)
        service.detach()
        service.detach()
        drainQueue()
        assertEquals(listOf("add tun0", "remove tun0"), calls)
    }

    @Test fun withoutRootNothingIsRemovedEither() {
        CarPlayVpnService.rootReplyRoute = { tunnel, add -> calls += "$add $tunnel"; false }
        start("tun0")
        await("refused") { lines.any { "no root route" in it } }
        service.detach()
        drainQueue()
        assertEquals(listOf("true tun0"), calls)
    }

    @Test fun aRouteAddedAfterTheConnectionEndedIsTakenBack() {
        val adding = CountDownLatch(1)
        val ended = CountDownLatch(1)
        CarPlayVpnService.rootReplyRoute = { tunnel, add ->
            calls += "${if (add) "add" else "remove"} $tunnel"
            if (add) { adding.countDown(); ended.await(5, TimeUnit.SECONDS) }
            true
        }
        start("tun0")
        assertTrue(adding.await(5, TimeUnit.SECONDS))
        service.detach() // while su still runs
        ended.countDown()
        await("taken back") { calls.size == 2 }
        drainQueue()
        assertEquals(listOf("add tun0", "remove tun0"), calls)
    }

    @Test fun aNewTunnelsRouteFollowsTheOldOnesRemoval() {
        start("tun0")
        await("added") { lines.any { "root route added" in it } }
        service.detach()
        start("tun1") // needed before, so it is added at once
        await("added again") { calls.size == 3 }
        assertEquals(listOf("add tun0", "remove tun0", "add tun1"), calls)
    }

    @Test fun aLateConnectionOfAnEndedAttachmentIsNotAnAnswer() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val config = AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480), port = 0)
        service.attachWireless(loopback, config, AirPlayIdentity(ByteArray(32), ByteArray(32), "test"),
            PairingStore(), null, listener, object : AirPlayMediaHandler {}, listenerIdentity = AirPlayListenerIdentity(1))
        java.net.ServerSocket(0, 1, loopback).use { old ->
            Socket(loopback, old.localPort).use {
                assertFalse(service.handleAccepted(generation() - 1, old, old.accept(), System.nanoTime()))
            }
        }
        assertFalse(ReflectionHelpers.getField(service, "tcpAccepted"))
    }
}
