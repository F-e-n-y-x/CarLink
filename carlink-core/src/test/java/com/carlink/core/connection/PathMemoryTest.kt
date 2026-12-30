package com.carlink.core.connection

import com.carlink.core.core.Engine
import com.carlink.core.settings.WirelessPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PathMemoryTest {
    private val memory = PathMemory(RuntimeEnvironment.getApplication())

    @Test fun `Wi-Fi Direct used once proves a wireless phone and is not the path to try first`() {
        assertFalse(memory.wasWireless(Engine.CARPLAY, "AA:01"))
        memory.rememberOnce(Engine.CARPLAY, "AA:01")
        assertNull(memory.lastWorking(Engine.CARPLAY, "AA:01"))
        assertTrue("else the phone list takes it for a phone on the cable", memory.wasWireless(Engine.CARPLAY, "aa:01"))
        memory.remember(Engine.CARPLAY, "AA:01", WirelessPath.SAME_WIFI)
        memory.rememberOnce(Engine.CARPLAY, "AA:01")
        assertEquals(WirelessPath.SAME_WIFI, memory.lastWorking(Engine.CARPLAY, "AA:01"))
        memory.forget("AA:01")
        assertFalse(memory.wasWireless(Engine.CARPLAY, "AA:01"))
    }
}
