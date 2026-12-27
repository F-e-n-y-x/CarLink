package com.carlink.core.connection

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.settings.UnifiedSettingsStore
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.CarPlayHostIntegration
import com.shilapi.xcertplay.mfi.BoardMfiScan
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.transport.I2cTransport
import com.shilapi.xcertplay.transport.I2cTransportException
import com.shilapi.xcertplay.transport.LinuxI2cTransport
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The Apple authentication coprocessor on this device's own board, such as an AI box's, reached over Linux I2C
 * (`/dev/i2c-N`, issue #39). DiPlay signs with it when its MFi target is [MfiTarget.I2C]; CarLink otherwise always uses
 * the offline identity. CarLink opens the node as an ordinary app, so the file's permissions and SELinux must allow it.
 *
 * The chip is searched for once per app start, when the driver turns the switch on, and when a found chip did not answer
 * a connection (its bus may have another number now). Until it is found the offline identity signs, if there is one.
 */
object BoardMfi {
    /** What the search for the chip came to, for Settings. */
    sealed interface Search {
        data object NotDone : Search
        data object Running : Search
        data class Found(val path: String) : Search
        /** CarLink opened at least one bus, and none has the chip. */
        data object NotFound : Search
        /** CarLink may open none of the buses, or there are none. */
        data object NoAccess : Search
    }

    private const val TAG = "CarLink"

    /** Per bus: a chip answers within a few tries once awake. */
    private const val PROBE_MILLIS = 300L

    /** By name: stock SELinux lets an app open a node it has access to, but not list /dev. */
    private val BUSES = (0..31).map { "/dev/i2c-$it" }

    private val _search = MutableStateFlow<Search>(Search.NotDone)
    val search: StateFlow<Search> = _search.asStateFlow()

    /** Writes DiPlay's MFi target for the next session; never blocks. Runs before each start's authentication check. */
    fun select(context: Context, useBoardChip: Boolean, savedPath: String) {
        val app = context.applicationContext
        val path = savedPath.trim()
        if (useBoardChip && path.isNotEmpty()) {
            if (AirPlayPersistence.loadMfiI2cPath(app) != path) AirPlayPersistence.saveMfiI2cPath(app, path)
            if (AirPlayPersistence.loadMfiTarget(app) != MfiTarget.I2C) AirPlayPersistence.saveMfiTarget(app, MfiTarget.I2C)
            return
        }
        if (AirPlayPersistence.loadMfiTarget(app) == MfiTarget.I2C) AirPlayPersistence.saveMfiTarget(app, MfiTarget.LOCAL)
        if (useBoardChip) searchFrom(app, Search.NotDone)
    }

    /** The driver turned the switch on (search now, also after an earlier search) or off (forget the chip). */
    fun onSwitch(context: Context, on: Boolean) {
        val app = context.applicationContext
        if (on) return searchFrom(app, _search.value)
        UnifiedSettingsStore(app).saveBoardMfiPath("")
        if (_search.value != Search.Running) _search.value = Search.NotDone
    }

    /** Settings shows the switch: it must not say "looking" while nothing looks. */
    fun searchIfNeeded(context: Context) {
        val settings = UnifiedSettingsStore(context).load()
        if (settings.useBoardMfi && settings.boardMfiPath.isBlank()) searchFrom(context.applicationContext, Search.NotDone)
    }

    /**
     * The engine asked the chip at the saved path. Without an answer the offline identity must be ready to sign, and the
     * chip is looked for again; the saved path stays, as the chip may only be asleep.
     */
    fun onAsked(context: Context, answered: Boolean) {
        val app = context.applicationContext
        val settings = UnifiedSettingsStore(app).load()
        if (!answered) CarPlayHostIntegration.installOfflineIdentity(app)
        // Switched off while the engine was asking: nothing to look for or to show.
        if (!settings.useBoardMfi) return
        if (answered) {
            _search.value = Search.Found(settings.boardMfiPath)
            return
        }
        searchFrom(app, _search.value)
    }

    /** Starts the search in the background if its state is still [state] and none is running. */
    private fun searchFrom(app: Context, state: Search) {
        if (state == Search.Running || !_search.compareAndSet(state, Search.Running)) return
        Thread({
            val result = runCatching { detect(LinuxI2cTransport::open) }
                .onFailure { EventLog.add(TAG, "Board MFi chip search failed: $it") }.getOrDefault(Search.NotFound)
            _search.value = keep(app, result)
            // A start blocked on the missing offline identity can use the chip now.
            if (_search.value is Search.Found) Handler(Looper.getMainLooper()).post { Connection.get(app).onSettingsChanged() }
        }, "carlink-board-mfi").apply { isDaemon = true }.start()
    }

    /** Saves what the search found, unless the driver turned the switch off meanwhile; returns the state to show. */
    internal fun keep(app: Context, result: Search): Search {
        EventLog.add(TAG, "Board MFi chip: $result")
        val store = UnifiedSettingsStore(app)
        if (!store.load().useBoardMfi) return Search.NotDone
        if (result is Search.Found) store.saveBoardMfiPath(result.path)
        return result
    }

    /** The first bus CarLink may open that has the chip. Blocking. */
    internal fun <T> detect(open: (String) -> T): Search where T : I2cTransport, T : Closeable {
        var opened = false
        for (path in BUSES) {
            val bus = try {
                open(path)
            } catch (_: I2cTransportException) {
                continue // no such bus, or not for CarLink
            }
            opened = true
            if (bus.use { BoardMfiScan.find(it, PROBE_MILLIS) } != null) return Search.Found(path)
        }
        return if (opened) Search.NotFound else Search.NoAccess
    }

    /** Whether the file permissions let CarLink use any bus: most stereos have none, and need no switch. */
    fun mayOpenABus(): Boolean = BUSES.any { File(it).run { canRead() && canWrite() } }
}
