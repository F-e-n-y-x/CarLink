package com.carlink.core.perf

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.TrafficStats
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import com.carlink.core.diagnostics.EventLog

/**
 * Field logging for the UI-lag and reconnect work (docs/perf/LEDGER.md B1): `PERF ui`, `PERF stall`,
 * `PERF net` and `PERF cpu` lines. Read-only; nothing here changes behaviour.
 *
 * The main process writes to CarLink's log, `:aa` to DiAuto's journal (both are in the export).
 */
object PerfProbe {
    private const val TICK_MS = 10_000L
    private const val STALL_MS = 250L
    private const val STALL_GAP_MS = 2_000L
    private const val MAX_SAMPLES = 12

    @Volatile private var installed = false
    private lateinit var out: (String) -> Unit
    private lateinit var worker: Handler
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var resumed: Activity? = null
    private val frames = HashMap<String, Frames>()

    /** Android Auto's frames from phone to screen (FrameTrace), through DiAuto's videoTrace hook. */
    private fun installFrameTrace() {
        val trace = FrameTrace { line -> out(line) }
        com.andrerinas.openheadunit.HostIntegration.videoTrace = object : com.andrerinas.openheadunit.HostIntegration.VideoTrace {
            override fun onMessage(nowNs: Long, flags: Int, bytes: Int, phoneUs: Long) { trace.onMessage(nowNs, flags, bytes, phoneUs) }
            override fun onFrameComplete(arrivalNs: Long) { trace.onFrameComplete(arrivalNs) }
            override fun onQueued(arrivalNs: Long, ptsUs: Long) { trace.onQueued(arrivalNs, ptsUs) }
            override fun onSkipped(count: Int) { trace.onSkipped(count) }
            override fun onRendered(ptsUs: Long, systemNs: Long) { trace.onRendered(ptsUs, systemNs) }
        }
    }

    /** One `PERF` line from outside this object, into the same sink (":aa" journal or the main EventLog). */
    fun emit(line: String) { if (installed) out(line) }

    /**
     * The `PERF` line sink is always set up (the `PERF exp` hand-off from `:aa` uses it, in release
     * too). The probes themselves (stall watcher, FrameMetrics, the 10 s tick, the receiver, the
     * frame trace, the logcat file) run only when [probes] is true.
     *
     * @param probes debug and field builds: the probes, and this process's logcat into files/perf/
     * (rolling, ~8 MB).
     */
    fun install(app: Application, engineProcess: Boolean, probes: Boolean) {
        if (installed) return
        out = if (engineProcess) { line -> com.andrerinas.openheadunit.utils.AppLog.i("PERF $line") }
            else { line -> EventLog.add(Perf.TAG, line) }
        installed = true
        if (!probes) return
        LogcatFile.start(app, if (engineProcess) "aa" else "main")
        worker = Handler(HandlerThread("carlink-perf", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }.looper)
        app.registerActivityLifecycleCallbacks(Lifecycle)
        if (engineProcess) Net.install(app)
        if (engineProcess) installFrameTrace()
        worker.postDelayed(::tick, TICK_MS)
        Thread(::watchMain, "carlink-perf-stall").apply { isDaemon = true; start() }
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        synchronized(frames) { frames.values.forEach { it.flush(now)?.let(out) } }
        val active = resumed != null || Net.groupUp
        if (active) Cpu.line()?.let(out)
        if (Net.groupUp) Net.sample()?.let(out)
        worker.postDelayed(::tick, TICK_MS)
    }

    // --- durable log -------------------------------------------------------------------------

    /**
     * The car's logcat holds minutes and DiAuto's journal about an hour; a drop or a slow start
     * from the morning must still be there in the evening. Reads this process's own logcat (no
     * permission needed) into files/perf/<name>.log, rolled at 2 MB, four files kept.
     */
    private object LogcatFile {
        private const val ROLL_BYTES = 2L * 1024 * 1024
        private const val KEEP = 4

        fun start(app: Application, name: String) {
            val dir = java.io.File(app.filesDir, "perf").apply { mkdirs() }
            Thread({
                while (true) {
                    runCatching { pump(dir, name) }
                    SystemClock.sleep(5_000)
                }
            }, "carlink-perf-logcat").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        }

        private fun pump(dir: java.io.File, name: String) {
            val proc = ProcessBuilder("logcat", "-v", "threadtime", "-T", "1", "--pid=${Process.myPid()}")
                .redirectErrorStream(true).start()
            // The caller starts a new logcat 5 s after any failure here: this one must end with it,
            // or every write error left one more logcat child running.
            try {
                var file = java.io.File(dir, "$name.log")
                var w = java.io.FileWriter(file, true)
                try {
                    w.write("--- ${java.util.Date()} pid=${Process.myPid()} ---\n")
                    proc.inputStream.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            if (LogcatNoise.matches(line)) continue
                            w.write(line); w.write('\n'.code)
                            if (file.length() >= ROLL_BYTES) {
                                w.close()
                                for (i in KEEP - 1 downTo 1) java.io.File(dir, "$name.${i - 1}.log".replace(".0.log", ".log"))
                                    .renameTo(java.io.File(dir, "$name.$i.log"))
                                file = java.io.File(dir, "$name.log")
                                w = java.io.FileWriter(file, false)
                            } else w.flush()
                        }
                    }
                } finally {
                    // Closing twice (rolled, then the new file failed to open) does nothing.
                    runCatching { w.close() }
                }
            } finally {
                // useLines closes the stream, but not when the writer failed to open first.
                runCatching { proc.inputStream.close() }
                proc.destroy()
            }
        }
    }

    // --- UI frames ---------------------------------------------------------------------------

    private class Frames(val screen: String, val budgetNs: Long) {
        val histMs = IntArray(251)
        var count = 0; var slow = 0; var frozen = 0; var maxMs = 0L
        val phases = LongArray(PHASES.size)

        fun add(m: FrameMetrics) {
            if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return
            val total = m.getMetric(FrameMetrics.TOTAL_DURATION)
            val ms = total / 1_000_000
            count++
            histMs[ms.coerceAtMost(250).toInt()]++
            if (ms > maxMs) maxMs = ms
            if (total > budgetNs) {
                slow++
                for (i in PHASES.indices) phases[i] += m.getMetric(PHASES[i].second)
            }
            if (ms >= 700) frozen++
        }

        fun flush(now: Long): String? {
            if (count == 0) return null
            val line = "ui $screen frames=$count slow=$slow frozen=$frozen p50=${rank(50)} p95=${rank(95)} p99=${rank(99)} max=$maxMs ms" +
                (if (slow > 0) " slowIn=" + PHASES.indices.sortedByDescending { phases[it] }.take(3)
                    .joinToString(",") { "${PHASES[it].first}:${phases[it] / 1_000_000 / slow}" } else "")
            histMs.fill(0); phases.fill(0); count = 0; slow = 0; frozen = 0; maxMs = 0
            return line
        }

        private fun rank(p: Int): Int {
            val want = (count * p + 99) / 100
            var seen = 0
            for (i in histMs.indices) { seen += histMs[i]; if (seen >= want) return i }
            return 250
        }
    }

    private val PHASES = listOf(
        "input" to FrameMetrics.INPUT_HANDLING_DURATION, "anim" to FrameMetrics.ANIMATION_DURATION,
        "layout" to FrameMetrics.LAYOUT_MEASURE_DURATION, "draw" to FrameMetrics.DRAW_DURATION,
        "sync" to FrameMetrics.SYNC_DURATION, "gpu-cmd" to FrameMetrics.COMMAND_ISSUE_DURATION,
        "swap" to FrameMetrics.SWAP_BUFFERS_DURATION, "delay" to FrameMetrics.UNKNOWN_DELAY_DURATION,
    )

    private object Lifecycle : Application.ActivityLifecycleCallbacks {
        private val listeners = HashMap<Activity, Window.OnFrameMetricsAvailableListener>()

        override fun onActivityResumed(activity: Activity) {
            resumed = activity
            startup = false
            out("screen ${activity.javaClass.simpleName} resumed")
            @Suppress("DEPRECATION")
            val hz = activity.windowManager.defaultDisplay.refreshRate.takeIf { it > 1f } ?: 60f
            val key = activity.javaClass.simpleName
            val f = synchronized(frames) { frames.getOrPut(key) { Frames(key, (1_000_000_000 / hz).toLong()) } }
            val l = Window.OnFrameMetricsAvailableListener { _, m, _ -> synchronized(frames) { f.add(m) } }
            runCatching { activity.window.addOnFrameMetricsAvailableListener(l, worker); listeners[activity] = l }
        }

        override fun onActivityPaused(activity: Activity) {
            if (resumed === activity) resumed = null
            listeners.remove(activity)?.let { runCatching { activity.window.removeOnFrameMetricsAvailableListener(it) } }
            val now = SystemClock.elapsedRealtime()
            worker.post { synchronized(frames) { frames[activity.javaClass.simpleName]?.flush(now)?.let(out) } }
        }

        override fun onActivityCreated(activity: Activity, state: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    // --- main-thread stalls ------------------------------------------------------------------

    /** Pings the main thread every 100 ms while a screen is up; a reply later than 250 ms is a stall, with its stack. */
    /** Watch from process start too: a cold start's freeze comes before the first resume. */
    @Volatile private var startup = true

    private fun watchMain() {
        var lastLogged = 0L
        while (true) {
            SystemClock.sleep(100)
            if (resumed == null && !startup) continue
            val sent = SystemClock.uptimeMillis()
            val reply = java.util.concurrent.atomic.AtomicLong(0L)
            val ping = Runnable { reply.set(SystemClock.uptimeMillis()) }
            main.post(ping)
            val samples = ArrayList<String>()
            var nextSample = STALL_MS
            while (reply.get() == 0L) {
                SystemClock.sleep(25)
                val waited = SystemClock.uptimeMillis() - sent
                if (waited >= nextSample && samples.size < MAX_SAMPLES) {
                    samples += "@${waited}ms " + Looper.getMainLooper().thread.stackTrace.take(10)
                        .joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
                    nextSample += STALL_MS
                }
                if (waited > 30_000) break
            }
            val answered = reply.get()
            val took = (if (answered == 0L) SystemClock.uptimeMillis() else answered) - sent
            if (took >= STALL_MS && sent - lastLogged > STALL_GAP_MS) {
                lastLogged = sent
                out("stall main ${took}ms screen=${resumed?.javaClass?.simpleName} samples=${samples.size}")
                samples.forEach { out("stall   $it") }
            }
        }
    }

    // --- CPU -----------------------------------------------------------------------------------

    private object Cpu {
        private var lastTicks = -1L; private var lastAt = 0L
        private val hz = 100L

        fun line(): String? {
            val stat = runCatching { java.io.File("/proc/self/stat").readText() }.getOrNull() ?: return null
            val f = stat.substringAfterLast(')').trim().split(' ')
            val ticks = (f.getOrNull(11)?.toLongOrNull() ?: return null) + (f.getOrNull(12)?.toLongOrNull() ?: 0)
            val threads = f.getOrNull(17)
            val now = SystemClock.elapsedRealtime()
            val prev = lastTicks; val prevAt = lastAt
            lastTicks = ticks; lastAt = now
            if (prev < 0) return null
            val pct = (ticks - prev) * 1000 / hz * 100 / (now - prevAt).coerceAtLeast(1)
            val rt = Runtime.getRuntime()
            return "cpu process=$pct% threads=$threads heap=${(rt.totalMemory() - rt.freeMemory()) / 1_048_576}MB"
        }
    }

    // --- Wi-Fi Direct and Wi-Fi (:aa only) -----------------------------------------------------

    private object Net {
        @Volatile var groupUp = false
        private lateinit var wifi: WifiManager
        private var rx = -1L; private var tx = 0L; private var at = 0L

        @SuppressLint("MissingPermission")
        fun install(app: Application) {
            wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_DISCOVERY_CHANGED_ACTION)
                addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            }
            app.registerReceiver(Receiver, filter, null, worker)
        }

        private object Receiver : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                runCatching { describe(intent) }.getOrNull()?.let(out)
            }
        }

        @Suppress("DEPRECATION")
        private fun describe(intent: Intent): String? = when (intent.action) {
            WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                val info = intent.getParcelableExtra<WifiP2pInfo>(WifiP2pManager.EXTRA_WIFI_P2P_INFO)
                val net = intent.getParcelableExtra<NetworkInfo>(WifiP2pManager.EXTRA_NETWORK_INFO)
                val group = intent.getParcelableExtra<WifiP2pGroup>(WifiP2pManager.EXTRA_WIFI_P2P_GROUP)
                groupUp = info?.groupFormed == true
                "net p2p connection formed=${info?.groupFormed} owner=${info?.isGroupOwner} state=${net?.detailedState} " +
                    "freq=${if (android.os.Build.VERSION.SDK_INT >= 29) group?.frequency else null} " +
                    "clients=${group?.clientList?.size} iface=${group?.`interface`} mine=${group?.networkName?.contains("CarLink")}"
            }
            WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION ->
                "net p2p enabled=${intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1) == WifiP2pManager.WIFI_P2P_STATE_ENABLED}"
            WifiP2pManager.WIFI_P2P_DISCOVERY_CHANGED_ACTION ->
                "net p2p discovery=${intent.getIntExtra(WifiP2pManager.EXTRA_DISCOVERY_STATE, -1) == WifiP2pManager.WIFI_P2P_DISCOVERY_STARTED}"
            WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> null
            WifiManager.WIFI_STATE_CHANGED_ACTION -> "net wifi enabled=${intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, -1) == WifiManager.WIFI_STATE_ENABLED}"
            WifiManager.NETWORK_STATE_CHANGED_ACTION -> {
                val net = intent.getParcelableExtra<NetworkInfo>(WifiManager.EXTRA_NETWORK_INFO)
                "net wifi station state=${net?.detailedState} ${station()}"
            }
            else -> null
        }

        /** The car's own Wi-Fi link (shares the radio with the group); never the network name. */
        @Suppress("DEPRECATION")
        private fun station(): String = runCatching {
            val i = wifi.connectionInfo
            if (i == null || i.networkId == -1) "station=none" else "station rssi=${i.rssi} freq=${i.frequency} link=${i.linkSpeed}Mbps"
        }.getOrDefault("station=?")

        fun sample(): String {
            val uid = Process.myUid()
            val r = TrafficStats.getUidRxBytes(uid); val t = TrafficStats.getUidTxBytes(uid)
            val now = SystemClock.elapsedRealtime()
            val rate = if (rx >= 0 && now > at) " rx=${(r - rx) * 8 / (now - at)}kbps tx=${(t - tx) * 8 / (now - at)}kbps" else ""
            rx = r; tx = t; at = now
            return "net sample ${station()}$rate"
        }
    }
}
