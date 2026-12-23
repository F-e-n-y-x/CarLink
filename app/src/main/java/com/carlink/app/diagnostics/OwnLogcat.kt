package com.carlink.app.diagnostics

import android.app.ActivityManager
import android.content.Context
import com.carlink.core.diagnostics.LogcatRedaction
import com.carlink.core.perf.LogcatNoise

/**
 * CarLink's own lines from the system log (logcat), for the shared connection log.
 *
 * The engines' journals stop at the last line they wrote, so a process that froze or crashed
 * leaves no trace in them (a radio's Android Auto session that froze after a few frames and
 * restarted ~20 s later showed nothing at all). logcat keeps what the journals cannot: an
 * uncaught exception's stack, a native crash ("Fatal signal 11") and its backtrace, and the
 * runtime's own lines up to the end.
 *
 * Without READ_LOGS (adb or root only) Android serves an app only the lines of its own UID, which
 * covers both processes (main and `:aa`) and earlier runs still in the ring buffer. The system's
 * own lines (ANR reports, the low-memory killer, "Process … has died") are not readable, so the
 * block says so. Call off the main thread.
 */
object OwnLogcat {
    const val MAX_LINES = 8_000

    /**
     * The block's size. Copy full log keeps the shared file's last ~288,000 characters, and this
     * block is its end: at half of that, the journals' newest lines still fit in the clip.
     */
    const val MAX_CHARS = 150_000
    private const val TIMEOUT_MS = 8_000L
    private const val FALLBACK_TIMEOUT_MS = 3_000L

    /** The buffer sets to try, most useful first: `crash` holds the stacks but is refused on some ROMs. */
    private val BUFFERS = listOf(listOf("-b", "main", "-b", "system", "-b", "crash") to TIMEOUT_MS, emptyList<String>() to FALLBACK_TIMEOUT_MS)

    /** What a logcat run gave: [lines] null means it could not be read ([error] says why); [partial] means it was cut off. */
    internal class Dump(val lines: List<String>?, val error: String? = null, val partial: Boolean = false)

    /** The titled block for the shared log. */
    fun block(context: Context): String {
        val dump = runCatching { dump() }.getOrElse { Dump(null, "${it.javaClass.simpleName}: ${it.message}") }
        return format(processes(context), dump.lines, dump.error, dump.partial, phoneNames(context))
    }

    /**
     * Pure formatting, for tests: [lines] null means logcat could not be read ([error] says why).
     * Each line goes through [LogcatRedaction] ([names] are the phone names to hide); the newest
     * lines are kept, up to [MAX_LINES] and [MAX_CHARS].
     */
    internal fun format(
        processes: List<String>,
        lines: List<String>?,
        error: String? = null,
        partial: Boolean = false,
        names: Collection<String> = emptyList(),
    ): String = buildString {
        appendLine("System log (logcat): CarLink's own lines only, both processes. Android does not let an app")
        appendLine("read the system's lines (freeze reports, the low-memory killer), so those are not here.")
        appendLine("Names, addresses and identifiers are hidden; lines that could hold a password or a name are left out.")
        appendLine("Running now: ${processes.ifEmpty { listOf("unknown") }.joinToString(", ")}")
        if (partial) appendLine("logcat did not finish in time: the lines below are what it gave until then.")
        appendLine()
        when {
            lines == null -> appendLine("(could not read logcat${error?.let { ": ${LogcatRedaction.redact(it) ?: "error left out"}" } ?: ""})")
            else -> when (val kept = newest(lines.filter { it.isNotBlank() && !noise(it) }.mapNotNull { LogcatRedaction.redact(it, names) })) {
                emptyList<String>() -> appendLine("(empty)")
                else -> kept.forEach { appendLine(it) }
            }
        }
    }

    /** The newest of [lines] that fit in [MAX_LINES] and [MAX_CHARS], in their order. */
    private fun newest(lines: List<String>): List<String> {
        var chars = 0
        val kept = lines.takeLast(MAX_LINES).asReversed().takeWhile { line -> chars += line.length + 1; chars <= MAX_CHARS }
        return kept.asReversed()
    }

    /**
     * Lines that fill the block without saying anything: the engine lines the perf logcat file
     * already leaves out ([LogcatNoise]) and the graphics stack's per-frame lines
     * (a third of the block on a MediaTek stereo).
     */
    internal fun noise(line: String) = LogcatNoise.matches(line) || line.contains(" BufferQueueProducer: ")

    /** This app's running processes as "name pid=N": a pid that changed since a line was written is a restart. */
    private fun processes(context: Context): List<String> = runCatching {
        val am = context.getSystemService(ActivityManager::class.java)
        am.runningAppProcesses.orEmpty().filter { it.uid == android.os.Process.myUid() }.map { "${it.processName} pid=${it.pid}" }
    }.getOrDefault(emptyList())

    /** The names of the phones paired with this stereo, to hide in the lines (none without the Bluetooth permission). */
    @android.annotation.SuppressLint("MissingPermission") // a SecurityException gives no names
    internal fun phoneNames(context: Context): List<String> = runCatching {
        context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty().mapNotNull { it.name }
    }.getOrDefault(emptyList())

    private fun dump(): Dump {
        var failure: String? = null
        for ((buffers, timeout) in BUFFERS) {
            val (lines, exit) = run(listOf("logcat", "-d", "-v", "threadtime") + buffers, timeout)
            when {
                exit == 0 -> return Dump(lines)
                // A run that hung after giving lines would hang again: keep what it gave.
                exit == null && lines.isNotEmpty() -> return Dump(lines, partial = true)
                // A refused run prints only its error (stderr is merged): that is not log content.
                else -> failure = if (exit == null) "no answer in ${timeout / 1000} s" else lines.firstOrNull { it.isNotBlank() }?.trim() ?: "exit $exit"
            }
        }
        return Dump(null, failure)
    }

    /** Runs [command] and keeps its last [MAX_LINES] lines; gives up after [timeoutMs]. Exit is null on a timeout. */
    private fun run(command: List<String>, timeoutMs: Long): Pair<List<String>, Int?> {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val out = ArrayDeque<String>()
        val reader = Thread({
            runCatching {
                process.inputStream.bufferedReader().forEachLine { line ->
                    // Noise leaves before it takes a place: per-frame lines (a third of a MediaTek stereo's)
                    // pushed older lines, a crash among them, out of the window.
                    if (line.isBlank() || noise(line)) return@forEachLine
                    synchronized(out) {
                        out.addLast(line)
                        if (out.size > MAX_LINES) out.removeFirst()
                    }
                }
            }
        }, "carlink-logcat-dump").apply { isDaemon = true; start() }
        val started = System.nanoTime()
        reader.join(timeoutMs)
        // The output can end a moment before the process is reaped, and exitValue() throws until then:
        // wait for the exit itself (Process.waitFor with a timeout needs API 26; CarLink runs from 25).
        val deadline = maxOf(started + timeoutMs * 1_000_000, System.nanoTime() + 200_000_000)
        var exit: Int? = null
        while (exit == null && System.nanoTime() < deadline) {
            exit = runCatching { process.exitValue() }.getOrNull()
            if (exit == null) Thread.sleep(20)
        }
        if (exit == null) process.destroy()
        reader.join(500)
        return synchronized(out) { out.toList() } to exit
    }
}
