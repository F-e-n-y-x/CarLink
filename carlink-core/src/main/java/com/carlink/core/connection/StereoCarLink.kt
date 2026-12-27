package com.carlink.core.connection

import android.content.Context
import android.os.Process
import com.andrerinas.openheadunit.connection.blink.StockCarLink
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.settings.CarLinkPreferences
import com.carlink.core.settings.RootMode
import com.shilapi.xcertplay.adb.AdbKeys
import com.shilapi.xcertplay.adb.LocalAdb

/**
 * The stereo's own Car Link 2.0 (com.syu.carlink, FYT units), switched off and on again on the driver's
 * tap (Settings › Connection). While it is enabled it reads the Bluetooth module's serial port
 * (/dev/rf_serial, /dev/auto_serial), so CarLink refuses that route: two readers split the phone's bytes.
 * Force stop is not enough, the app starts again; Android's own "Disable" is hidden on some firmware.
 *
 * An app may not disable another one, so the command runs in the stereo's own adb shell
 * (127.0.0.1:5555, the car may ask to allow debugging) or, without that, through `su`. The result is
 * always what the package manager says afterwards, never what the command printed. Never automatic:
 * the stereo's own CarPlay and Android Auto do not work while the app is off.
 */
object StereoCarLink {
    private const val TAG = "CarLink"
    private const val PER_USER_RANGE = 100_000

    enum class Result {
        DONE,
        /** Off, but a persistent system app: it keeps running, and reading the port, until the stereo restarts. */
        RESTART,
        /** adb is there but the driver has not allowed debugging yet. */
        NOT_APPROVED,
        /** No adb on this stereo's own address and no root. */
        NO_ACCESS,
        /** The command ran and the app is still as it was. */
        REFUSED,
    }

    fun state(context: Context): StockCarLink.State = StockCarLink.state(context.packageManager)

    /** Off as the package manager says; null where the app is not on this stereo (or cannot be read). */
    fun off(state: StockCarLink.State): Boolean? = when (state) {
        StockCarLink.State.ENABLED -> false
        StockCarLink.State.DISABLED, StockCarLink.State.DISABLED_PERSISTENT -> true
        StockCarLink.State.ABSENT, StockCarLink.State.UNKNOWN -> null
    }

    /** Switches the app off or on for this Android user. Blocking; the car or the root manager may ask. */
    fun set(context: Context, off: Boolean): Result {
        val app = context.applicationContext
        // Before the command: switching it on again must not be announced as the stereo's doing.
        if (!off) CarLinkPreferences(app).stereoCarLinkOff = false
        val result = set(off, command(off, Process.myUid() / PER_USER_RANGE), { state(app) }, { overAdb(app, it) }, RootMode::shell)
        if (off && (result == Result.DONE || result == Result.RESTART)) CarLinkPreferences(app).stereoCarLinkOff = true
        EventLog.add(TAG, "stereo's Car Link ${if (off) "off" else "on"}: $result (now ${state(app)})")
        return result
    }

    /**
     * True once when the driver switched the app off here and it is on again (the firmware or a factory
     * reset did it). Forgotten then, so a driver who enabled it in Android's settings is not told at every start.
     */
    fun cameBack(context: Context): Boolean {
        val preferences = CarLinkPreferences(context)
        if (!preferences.stereoCarLinkOff || state(context) != StockCarLink.State.ENABLED) return false
        preferences.stereoCarLinkOff = false
        EventLog.add(TAG, "stereo's Car Link is on again, though the driver switched it off")
        return true
    }

    internal fun command(off: Boolean, user: Int): String =
        if (off) "pm disable-user --user $user ${StockCarLink.PACKAGE}" else "pm enable --user $user ${StockCarLink.PACKAGE}"

    internal fun set(off: Boolean, command: String, state: () -> StockCarLink.State, adb: (String) -> LocalAdb.Access,
                     root: (String) -> Boolean): Result {
        fun outcome(): Result? = state().let { now ->
            when {
                off(now) != off -> null
                now == StockCarLink.State.DISABLED_PERSISTENT -> Result.RESTART
                else -> Result.DONE
            }
        }
        outcome()?.let { return it }
        val access = adb(command)
        if (access == LocalAdb.Access.READY) outcome()?.let { return it }
        val rooted = root(command)
        if (rooted) outcome()?.let { return it }
        return when {
            rooted || access == LocalAdb.Access.READY -> Result.REFUSED
            access == LocalAdb.Access.NOT_APPROVED -> Result.NOT_APPROVED
            else -> Result.NO_ACCESS
        }
    }

    private fun overAdb(app: Context, command: String): LocalAdb.Access = runCatching {
        LocalAdb(AdbKeys.load(app)).use { adb ->
            adb.connect(mayAsk = true).also { if (it == LocalAdb.Access.READY) adb.shell(command) }
        }
    }.getOrDefault(LocalAdb.Access.UNREACHABLE)
}
