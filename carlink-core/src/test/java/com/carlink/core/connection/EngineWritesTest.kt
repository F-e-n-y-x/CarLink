package com.carlink.core.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** #126 review: an Advanced edit made while the Automatic→Custom seed runs must land after it. */
class EngineWritesTest {
    @Test fun anEditDuringTheSeedLandsLastAndWins() {
        val stored = Collections.synchronizedList(mutableListOf<String>())
        var fps = 0
        val seedStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val seed = EngineWrites.submit {
            seedStarted.countDown()
            release.await(5, TimeUnit.SECONDS) // DeviceCapabilities.read + the IPC to :aa
            fps = 30; stored += "seed"
        }
        assertTrue(seedStarted.await(5, TimeUnit.SECONDS))
        // Two quick edits while the seed is still writing (Direct output, then fps 60).
        val direct = EngineWrites.submit { stored += "direct" }
        val edit = EngineWrites.submit { fps = 60; stored += "fps" }
        release.countDown()
        listOf(seed, direct, edit).forEach { it.get(5, TimeUnit.SECONDS) }
        assertEquals(listOf("seed", "direct", "fps"), stored)
        assertEquals("the driver's edit wins", 60, fps)
    }

    @Test fun aSessionWriteWaitsForTheSeed() {
        val order = Collections.synchronizedList(mutableListOf<String>())
        val seedStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val seed = EngineWrites.submit { seedStarted.countDown(); release.await(5, TimeUnit.SECONDS); order += "seed" }
        assertTrue(seedStarted.await(5, TimeUnit.SECONDS))
        val session = Thread { EngineWrites.exclusive { order += "session" } }.apply { start() }
        Thread.sleep(100)
        assertEquals("the session write is held while the seed runs", emptyList<String>(), order.toList())
        release.countDown()
        seed.get(5, TimeUnit.SECONDS); session.join(5_000)
        assertEquals(listOf("seed", "session"), order)
    }

    @Test fun aFailedWriteDoesNotStopTheNext() {
        EngineWrites.submit { error("IPC to :aa failed") }
        var ran = false
        EngineWrites.submit { ran = true }.get(5, TimeUnit.SECONDS)
        assertTrue(ran)
    }
}
