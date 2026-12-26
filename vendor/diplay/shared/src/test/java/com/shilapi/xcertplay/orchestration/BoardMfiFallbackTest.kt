package com.shilapi.xcertplay.orchestration

import android.os.Looper
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.AirPlayMediaHandler
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.PairingStore
import com.shilapi.xcertplay.mfi.CachedCertificateAuthenticator
import com.shilapi.xcertplay.mfi.LocalMfiAuthenticationClient
import com.shilapi.xcertplay.mfi.LocalMfiAuthenticationClientTest
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import com.shilapi.xcertplay.transport.LinuxI2cBridge
import com.shilapi.xcertplay.transport.LinuxI2cNativeException
import com.shilapi.xcertplay.transport.LinuxI2cTransport
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.util.ReflectionHelpers

/** CarLink (#39): who signs when the controller is told to use the board's MFi chip. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, shadows = [BoardMfiFallbackTest.NavigationOutputs::class])
class BoardMfiFallbackTest {
    /** As in DiPlayAuthenticationTest: no periodic output worker. */
    @Implements(com.shilapi.xcertplay.hud.BydNavigationOutputs::class, isInAndroidSdk = false)
    class NavigationOutputs {
        @Implementation fun start(context: android.content.Context) = Unit
    }

    /** A bus with a chip at 0x10, or with nothing on it. */
    private class Bus(private val chip: Boolean, private val onCertificateLength: () -> Unit = {}) : LinuxI2cBridge {
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        private var register = 0
        override fun open(devicePath: String): Int = opened.incrementAndGet()
        override fun close(handle: Int) { closed.incrementAndGet() }
        override fun transaction(handle: Int, address7Bit: Int, writeData: ByteArray, readLength: Int): ByteArray {
            if (!chip || address7Bit != 0x10) throw LinuxI2cNativeException(121, "I2C_RDWR failed: errno=121 (Remote I/O error)")
            if (writeData.isNotEmpty()) register = writeData[0].toInt() and 0xff
            if (readLength == 0) return ByteArray(0)
            if (register == 0x30) onCertificateLength()
            return when (register) {
                0x00 -> byteArrayOf(5)
                0x02 -> byteArrayOf(2)
                0x30 -> byteArrayOf(0, 100)
                else -> ByteArray(readLength)
            }
        }
    }

    private val context get() = RuntimeEnvironment.getApplication()
    private val offlineFiles get() = File(context.noBackupFilesDir, LocalMfiAuthenticationClient.DIRECTORY)
    private val statuses = CopyOnWriteArrayList<CarPlayStatus>()
    private val answers = CopyOnWriteArrayList<Boolean>()
    private var controller: CarPlayController? = null

    @After fun tearDown() {
        CarPlayController.onBoardMfi = null
        controller?.close()
        assertTrue(controller?.awaitClosed(5_000) ?: true)
    }

    private fun start(bus: Bus) {
        shadowOf(context).declareActionUnbindable("com.ts.car.someip.SomeIpServerService")
        val created = CarPlayController(context,
            CarPlayRuntimeConfig(mfiTarget = MfiTarget.I2C, linuxI2cPath = "/dev/i2c-0",
                identification = Iap2IdentificationConfig("test", "test", "test", "test", "1", "1", 3)),
            AirPlayConfig("test", "02:00:00:00:00:02", "02:00:00:00:00:01", "1", AirPlayDisplayConfig(1920, 990)),
            AirPlayIdentity.generate(), PairingStore(), object : AirPlaySessionListener {}, object : AirPlayMediaHandler {},
            { statuses.add(it) },
        )
        controller = created
        created.openBoardBus = { LinuxI2cTransport.open(it, bus) }
        created.javaClass.getDeclaredMethod("startMfi").apply { isAccessible = true }.invoke(created)
    }

    /** The search, then the offline identity it queues behind itself. */
    private fun awaitWorker() {
        val worker = ReflectionHelpers.getField<ExecutorService>(controller, "executor")
        repeat(2) { worker.submit {}.get(20, TimeUnit.SECONDS) }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun signer() = ReflectionHelpers.getField<MfiSession?>(controller, "mfiSession")?.client

    @Test fun aSilentChipLeavesTheSigningToTheOfflineFiles() {
        val bus = Bus(chip = false)
        // As CarLink's hook: the files are installed only once they are needed.
        CarPlayController.onBoardMfi = { answered ->
            answers += answered
            assertTrue(offlineFiles.mkdirs())
            LocalMfiAuthenticationClientTest.write(offlineFiles)
        }
        start(bus)
        awaitWorker()
        assertEquals(listOf(false), answers.toList())
        assertTrue("${signer()}", signer() is LocalMfiAuthenticationClient)
        assertEquals(64, signer()!!.signChallenge(ByteArray(32) { it.toByte() }).size)
        assertTrue("$statuses", CarPlayStatus.MfiReady in statuses)
        assertFalse("$statuses", statuses.any { it == CarPlayStatus.WaitingForMfi || it is CarPlayStatus.Failed })
        assertEquals("the silent bus is closed", bus.opened.get(), bus.closed.get())
    }

    @Test fun aSilentChipWithoutOfflineFilesIsReported() {
        val bus = Bus(chip = false)
        start(bus)
        awaitWorker()
        assertTrue("$statuses", CarPlayStatus.WaitingForMfi in statuses)
        assertFalse("$statuses", CarPlayStatus.MfiReady in statuses)
        assertEquals(null, signer())
    }

    @Test fun aChipThatAnswersSignsAlthoughThereAreOfflineFiles() {
        assertTrue(offlineFiles.mkdirs())
        LocalMfiAuthenticationClientTest.write(offlineFiles)
        CarPlayController.onBoardMfi = { answers += it }
        start(Bus(chip = true))
        awaitWorker()
        assertEquals(listOf(true), answers.toList())
        assertTrue("${signer()}", signer() is CachedCertificateAuthenticator)
    }

    @Test fun aControllerClosedDuringTheSearchClosesTheBus() {
        val bus = Bus(chip = true, onCertificateLength = { controller!!.close() })
        start(bus)
        assertTrue(controller!!.awaitClosed(5_000))
        assertEquals(1, bus.opened.get())
        assertEquals(1, bus.closed.get())
        assertFalse(CarPlayStatus.MfiReady in statuses)
    }
}
