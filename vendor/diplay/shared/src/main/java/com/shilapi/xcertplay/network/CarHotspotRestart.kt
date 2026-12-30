package com.shilapi.xcertplay.network

import android.content.Context
import android.os.Build
import java.net.Inet4Address
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * CarLink: restarts a car hotspot that Android calls on while nothing carries it (a Topway TS18 after sleep, DiPlay
 * issue #1500). The idea and the 5 s wait are from upstream PR #1501 by faizannazir; the code is CarLink's.
 *
 * Whatever happens after the stop was asked for, the hotspot is started again: that part runs on its own thread,
 * which neither a cancelled connection nor a passed deadline ends.
 */
object CarHotspotRestart {
    /**
     * A restart is under way, late watch included: a hotspot that reads off now is off because of it and comes back, so
     * a retry in between is told "not ready" (tried again), not "the hotspot is off" (final).
     */
    @Volatile
    var running = false
        private set

    /** Whether an app-side start already worked on this firmware. Without that proof a stop could not be undone. */
    fun canStartAgain(context: Context): Boolean = prefs(context).getString(KEY_STARTED_ON, null) == Build.FINGERPRINT

    /** The app-side start switched the hotspot on. */
    internal fun rememberStart(context: Context) {
        if (!canStartAgain(context)) prefs(context).edit().putString(KEY_STARTED_ON, Build.FINGERPRINT).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences("diplay_car_hotspot", Context.MODE_PRIVATE)

    /** Blocking, not on the main thread. True when the hotspot stopped and is on again. */
    fun restart(context: Context, cancelled: () -> Boolean, log: (String) -> Unit): Boolean {
        val app = context.applicationContext
        return runDetached(cancelled) { answer ->
            run(
                lock = CarHotspotTethering::tryLock,
                unlock = CarHotspotTethering::unlock,
                stop = { PlatformTetheringStart.stop(app, log) },
                stopped = { CarHotspotStatus.isStopped(app) },
                start = { CarHotspotTethering.enable(app, isCancelled = { false }, log = log) == CarHotspotTethering.Result.READY },
                log = log,
                answer = answer,
            )
        }
    }

    /** Runs [work] on its own thread; a caller that is cancelled or tired of waiting leaves it to finish. */
    internal fun runDetached(cancelled: () -> Boolean, waitMillis: Long = CALLER_WAIT_MILLIS, work: ((Boolean) -> Unit) -> Unit): Boolean {
        if (cancelled()) return false
        val result = CompletableFuture<Boolean>()
        running = true
        Thread({
            try {
                work { result.complete(it) }
            } finally {
                running = false
                result.complete(false)
            }
        }, "carlink-hotspot-restart").start()
        val end = System.nanoTime() + waitMillis * 1_000_000L
        while (!cancelled() && System.nanoTime() < end) {
            try {
                return result.get(100, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return false
    }

    /** The whole restart; [answer] is called once the connection need not wait any longer. */
    internal fun run(
        lock: () -> Boolean,
        unlock: () -> Unit,
        stop: () -> Unit,
        stopped: () -> Boolean,
        start: () -> Boolean,
        log: (String) -> Unit,
        answer: (Boolean) -> Unit,
        sleep: (Long) -> Unit = Thread::sleep,
    ) {
        fun startAgain(): Boolean {
            sleep(SETTLE_MILLIS)
            repeat(START_TRIES) { attempt ->
                if (attempt > 0) sleep(START_RETRY_MILLIS)
                if (runCatching(start).getOrDefault(false)) return true.also { log("car hotspot restart: the hotspot is on again") }
                log("car hotspot restart: start ${attempt + 1} of $START_TRIES did not switch it on")
            }
            return false
        }
        fun isStopped() = runCatching(stopped).getOrDefault(false)
        fun stopsWithin(millis: Long): Boolean {
            repeat((millis / POLL_MILLIS).toInt()) {
                if (isStopped()) return true
                sleep(POLL_MILLIS)
            }
            return isStopped()
        }
        if (!lock()) return log("car hotspot restart: the hotspot is being switched already; left alone")
        val refused: Throwable?
        try {
            log("car hotspot restart: stopping the hotspot")
            refused = runCatching(stop).exceptionOrNull()
            if (refused != null) log("car hotspot restart: stop refused ${CarHotspotTethering.describe(refused)}")
            if (stopsWithin(if (refused == null) STOP_WAIT_MILLIS else 0)) return answer(startAgain())
        } finally {
            unlock()
        }
        log("car hotspot restart: Android still calls the hotspot on")
        answer(false)
        // A stop that takes effect only now would leave the hotspot off. One Android turned down never does: the driver did it.
        if (!turnedDown(refused) && stopsWithin(LATE_STOP_MILLIS)) startAgain()
    }

    private fun turnedDown(refused: Throwable?): Boolean =
        generateSequence(refused) { it.cause }.take(8).any { it is SecurityException || it is ReflectiveOperationException && it !is java.lang.reflect.InvocationTargetException }

    private const val KEY_STARTED_ON = "app_start_worked_on"
    private const val POLL_MILLIS = 250L
    private const val STOP_WAIT_MILLIS = 4_000L
    private const val LATE_STOP_MILLIS = 15_000L
    private const val SETTLE_MILLIS = 500L
    private const val START_TRIES = 3
    private const val START_RETRY_MILLIS = 2_000L
    private const val CALLER_WAIT_MILLIS = 10_000L
}

/** Unisoc's mobile data (seth_, sipa_eth), and IPv4 over an IPv6-only network (v4-rmnet_data0). */
private val NEVER_THE_HOTSPOT = listOf("seth_", "sipa_eth", "v4-")

/**
 * CarLink: Android calls the hotspot on, and nothing that could carry it has an IPv4 address, so no device can be using
 * it. Anything that cannot be read, and any address that might be the hotspot's, says no: a mistyped interface name
 * must not cut off a hotspot that works.
 */
internal fun hotspotStuck(snapshot: HotspotNetworkSnapshot, configuredInterface: String?): Boolean {
    if (!snapshot.consistent || snapshot.apEnabled != true || snapshot.wifiUpstreams == null || snapshot.interfaces.isEmpty()) return false
    // A hotspot behind a wired interface (eth0.3) is not Android's to restart.
    if (!configuredInterface.isNullOrBlank() && !wirelessInterfaceName(configuredInterface.trim())) return false
    return snapshot.interfaces.none { iface ->
        iface.addresses.any { it is Inet4Address && publishesHotspotAddress(it) } &&
            !mobileDataInterfaceName(iface.name) && NEVER_THE_HOTSPOT.none(iface.name::startsWith) &&
            iface.name !in snapshot.wifiUpstreams && (iface.wireless || iface.name != snapshot.defaultInterface)
    }
}
