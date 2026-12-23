package com.carlink.core.connection

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.settings.UnifiedSettingsStore
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.mfi.MfiAuthenticationClient
import com.shilapi.xcertplay.mfi.MfiDeviceScanner
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.transport.LinuxI2cTransport
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The Apple authentication coprocessor on this device's own board, such as an AI box's, reached over Linux I2C
 * (`/dev/i2c-N`, issue #39). DiPlay signs with it when its MFi target is [MfiTarget.I2C]; CarLink otherwise always uses
 * the offline identity. CarLink opens the node as an ordinary app, so the file's permissions and SELinux must allow it.
 *
 * [select] runs before every CarPlay start's authentication check (Connection.enginePreflight): with no chip path saved
 * it starts one background [detect] and keeps the offline identity for this session; the next session uses the chip.
 */
object BoardMfi {
    private const val TAG = "CarLink"

    /** Per bus: a chip answers within a few retries once awake (DiPlay's runtime probe allows 15 s). */
    private const val PROBE_MILLIS = 300L

    private val detecting = AtomicBoolean(false)

    /** Writes DiPlay's MFi target for the next session; never blocks. */
    fun select(context: Context, useBoardChip: Boolean, savedPath: String) {
        val app = context.applicationContext
        val path = savedPath.trim()
        when {
            useBoardChip && path.isNotEmpty() -> {
                if (AirPlayPersistence.loadMfiI2cPath(app) != path) AirPlayPersistence.saveMfiI2cPath(app, path)
                if (AirPlayPersistence.loadMfiTarget(app) != MfiTarget.I2C) AirPlayPersistence.saveMfiTarget(app, MfiTarget.I2C)
            }
            else -> {
                if (AirPlayPersistence.loadMfiTarget(app) == MfiTarget.I2C) AirPlayPersistence.saveMfiTarget(app, MfiTarget.LOCAL)
                if (useBoardChip) detectInBackground(app)
            }
        }
    }

    private fun detectInBackground(app: Context) {
        if (!detecting.compareAndSet(false, true)) return
        Thread({
            try {
                val found = detect()
                EventLog.add(TAG, if (found != null) "Board MFi chip found on $found" else "No board MFi chip answered on ${candidates().map { it.path }}")
                if (found != null) {
                    val store = UnifiedSettingsStore(app)
                    val settings = store.load()
                    if (settings.useBoardMfi) {
                        store.save(settings.copy(boardMfiPath = found))
                        // A start blocked on the missing offline identity can use the chip now.
                        Handler(Looper.getMainLooper()).post { Connection.get(app).onSettingsChanged() }
                    }
                }
            } finally {
                detecting.set(false)
            }
        }, "carlink-board-mfi").apply { isDaemon = true }.start()
    }

    /** The first `/dev/i2c-N` this app may open whose 0x10 or 0x11 answers as an MFi chip. Blocking. */
    fun detect(): String? = candidates().firstNotNullOfOrNull { device ->
        runCatching {
            LinuxI2cTransport.open(device.path).use { transport ->
                MfiDeviceScanner(transport, probeTimeoutMillis = PROBE_MILLIS).scan().chip
                    ?.takeIf { isAuthenticationProtocol(MfiAuthenticationClient(transport, it.address7Bit).protocolMajor()) }
                    ?.let { device.path }
            }
        }.getOrNull()
    }

    /** Apple's chips speak version 2 or 3. The scan alone also accepts another device at that address, such as a sensor. */
    internal fun isAuthenticationProtocol(major: Int): Boolean = major in 2..3

    /** Readable and writable I2C buses, lowest number first. */
    fun candidates(): List<File> =
        File("/dev").listFiles { file -> file.name.matches(Regex("i2c-\\d+")) && file.canRead() && file.canWrite() }
            ?.sortedBy { it.name.removePrefix("i2c-").toInt() }
            .orEmpty()
}
