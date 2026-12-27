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
 * Force stop frees it only until something starts the app again, which FYT's com.syu.ms can do within
 * seconds (it keeps the app bound); Android's own "Disable" is hidden on some firmware.
 *
 * An app may not disable another one, so the command runs in the stereo's own adb shell
 * (127.0.0.1:5555, the car may ask to allow debugging) or, without that, through `su`. The result is
 * always what the package manager says afterwards, never what the command printed. Never automatic:
 * the stereo's own CarPlay and Android Auto do not work while the app is off.
 */
object StereoCarLink {
    private const val TAG = "CarLink"
    private const val PER_USER_RANGE = 100_000
    /** `pm` starts a Java process and force-stops the app: many seconds on a slow stereo. */
    private const val SHELL_TIMEOUT_MILLIS = 30_000
    private const val SETTLE_TRIES = 6
    private const val SETTLE_MILLIS = 500L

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
        StockCarLink.State.ENABLED, StockCarLink.State.STOPPED -> false
        StockCarLink.State.DISABLED, StockCarLink.State.DISABLED_PERSISTENT -> true
        StockCarLink.State.ABSENT, StockCarLink.State.UNKNOWN -> null
    }

    /** Switches the app off or on for this Android user. Blocking; the car or the root manager may ask. */
    fun set(context: Context, off: Boolean): Result {
        val app = context.applicationContext
        // Before the command: switching it on again must not be announced as the stereo's doing.
        if (!off) CarLinkPreferences(app).stereoCarLinkOff = false
        val result = set(off, command(off, Process.myUid() / PER_USER_RANGE), { state(app) }, { overAdb(app, it) }, RootMode::shell,
            settle = { Thread.sleep(SETTLE_MILLIS) })
        if (off && (result == Result.DONE || result == Result.RESTART)) CarLinkPreferences(app).stereoCarLinkOff = true
        EventLog.add(TAG, "stereo's Car Link ${if (off) "off" else "on"}: $result (now ${state(app)})")
        return result
    }

    /**
     * True while the driver's last word here was "off" and the app is on again (the firmware or a factory
     * reset did it), until they closed the message ([seen]).
     */
    fun cameBack(context: Context): Boolean =
        CarLinkPreferences(context).stereoCarLinkOff && state(context) == StockCarLink.State.ENABLED

    /** The driver closed the message: a driver who enabled the app in Android's settings is not told at every start. */
    fun seen(context: Context) { CarLinkPreferences(context).stereoCarLinkOff = false }

    internal fun command(off: Boolean, user: Int): String =
        if (off) "pm disable-user --user $user ${StockCarLink.PACKAGE}" else "pm enable --user $user ${StockCarLink.PACKAGE}"

    internal fun set(off: Boolean, command: String, state: () -> StockCarLink.State, adb: (String) -> LocalAdb.Access,
                     root: (String) -> Boolean, settle: () -> Unit = {}): Result {
        fun outcome(): Result? = state().let { now ->
            when {
                off(now) != off -> null
                now == StockCarLink.State.DISABLED_PERSISTENT -> Result.RESTART
                else -> Result.DONE
            }
        }
        outcome()?.let { return it }
        // The command ran: Android may take a moment longer than the shell. Never "could not" for a change still under way.
        fun settled(): Result? {
            repeat(SETTLE_TRIES) { outcome()?.let { return it }; settle() }
            return outcome()
        }
        val access = adb(command)
        if (access == LocalAdb.Access.READY) settled()?.let { return it }
        val rooted = root(command)
        if (rooted) settled()?.let { return it }
        return when {
            rooted || access == LocalAdb.Access.READY -> Result.REFUSED
            access == LocalAdb.Access.NOT_APPROVED -> Result.NOT_APPROVED
            else -> Result.NO_ACCESS
        }
    }

    private fun overAdb(app: Context, command: String): LocalAdb.Access = runCatching {
        LocalAdb(AdbKeys.load(app)).use { adb ->
            adb.connect(mayAsk = true).also { if (it == LocalAdb.Access.READY) adb.shell(command, SHELL_TIMEOUT_MILLIS) }
        }
    }.getOrDefault(LocalAdb.Access.UNREACHABLE)
}
