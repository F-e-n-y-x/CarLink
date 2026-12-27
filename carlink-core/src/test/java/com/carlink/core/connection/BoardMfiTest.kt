package com.carlink.core.connection

import android.app.Application
import com.carlink.core.connection.BoardMfi.Search
import com.carlink.core.settings.UnifiedSettings
import com.carlink.core.settings.UnifiedSettingsStore
import com.shilapi.xcertplay.transport.I2cTransport
import com.shilapi.xcertplay.transport.I2cTransportException
import java.io.Closeable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class BoardMfiTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val asked = mutableListOf<String>()
    private var closed = 0

    /** A bus whose devices are given as address to (protocol version, certificate length). */
    private inner class Bus(private val devices: Map<Int, Pair<Int, Int>>) : I2cTransport, Closeable {
        private var register = 0
        override fun transaction(address7Bit: Int, writeData: ByteArray, readLength: Int): ByteArray {
            val (protocol, certificate) = devices[address7Bit] ?: throw I2cTransportException.Nack("empty")
            if (writeData.isNotEmpty()) register = writeData[0].toInt() and 0xff
            return when (register) {
                0x00 -> byteArrayOf(5)
                0x02 -> byteArrayOf(protocol.toByte())
                0x30 -> byteArrayOf((certificate shr 8).toByte(), certificate.toByte())
                else -> ByteArray(readLength)
            }.copyOf(readLength)
        }
        override fun close() { closed++ }
    }

    private fun detect(vararg buses: Pair<Int, Bus>): Search = BoardMfi.detect { path ->
        asked += path
        mapOf(*buses)[path.removePrefix("/dev/i2c-").toInt()] ?: throw I2cTransportException.DeviceUnavailable("no such node")
    }

    /** Buses are asked for by name: stock SELinux lets no app list /dev. */
    @Test fun theChipsBusIsFoundByName() {
        assertEquals(Search.Found("/dev/i2c-6"), detect(1 to Bus(emptyMap()), 6 to Bus(mapOf(0x11 to (2 to 908)))))
        assertEquals((0..6).map { "/dev/i2c-$it" }, asked)
        assertEquals("every opened bus is closed", 2, closed)
    }

    @Test fun anotherDeviceAtTheChipsAddressDoesNotHideIt() {
        assertEquals(Search.Found("/dev/i2c-0"), detect(0 to Bus(mapOf(0x10 to (0x41 to 0), 0x11 to (2 to 908)))))
    }

    @Test fun noChipAndNoAccessAreToldApart() {
        assertEquals(Search.NotFound, detect(0 to Bus(mapOf(0x10 to (0x41 to 0)))))
        assertEquals(Search.NoAccess, detect())
        assertEquals((0..31).map { "/dev/i2c-$it" }, asked.takeLast(32))
    }

    /** The search ends behind the settings screen's back: what the driver changes there meanwhile must not undo it. */
    @Test fun aSettingChangedMeanwhileKeepsTheFoundPath() {
        val store = UnifiedSettingsStore(app)
        store.save(UnifiedSettings(useBoardMfi = true))
        val shown = store.load()
        store.saveBoardMfiPath("/dev/i2c-6")
        store.save(shown.copy(resumeMusic = true), shown = shown)
        assertEquals("/dev/i2c-6", store.load().boardMfiPath)
        assertTrue(store.load().resumeMusic)
    }

    /** A firmware update may number the buses anew; a chip that is only asleep keeps its path. */
    @Test fun aSilentChipsPathFollowsTheChipAndIsNeverForgotten() {
        val store = UnifiedSettingsStore(app)
        store.save(UnifiedSettings(useBoardMfi = true))
        store.saveBoardMfiPath("/dev/i2c-1")
        assertEquals(Search.NotFound, BoardMfi.keep(app, Search.NotFound))
        assertEquals("/dev/i2c-1", store.load().boardMfiPath)
        assertEquals(Search.Found("/dev/i2c-6"), BoardMfi.keep(app, Search.Found("/dev/i2c-6")))
        assertEquals("/dev/i2c-6", store.load().boardMfiPath)
    }

    /** Settings said "no chip answered" on after the chip had woken up. */
    @Test fun aChipThatAnswersAgainIsShownAsFound() {
        val store = UnifiedSettingsStore(app)
        store.save(UnifiedSettings(useBoardMfi = true))
        store.saveBoardMfiPath("/dev/i2c-1")
        BoardMfi.onAsked(app, answered = true)
        assertEquals(Search.Found("/dev/i2c-1"), BoardMfi.search.value)
    }

    /** The engine asks for up to 5 s, long enough to turn the switch off: then no bus is searched. */
    @Test fun switchedOffWhileTheEngineAsksNothingIsSearched() {
        UnifiedSettingsStore(app).save(UnifiedSettings(useBoardMfi = false))
        BoardMfi.onSwitch(app, on = false)
        for (answered in listOf(false, true)) {
            BoardMfi.onAsked(app, answered)
            assertEquals("answered=$answered", Search.NotDone, BoardMfi.search.value)
        }
    }

    @Test fun switchedOffDuringTheSearchNothingIsSaved() {
        val store = UnifiedSettingsStore(app)
        store.save(UnifiedSettings(useBoardMfi = false))
        assertEquals(Search.NotDone, BoardMfi.keep(app, Search.Found("/dev/i2c-6")))
        assertEquals("", store.load().boardMfiPath)
    }
}
