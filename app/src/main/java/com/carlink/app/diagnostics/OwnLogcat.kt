package com.carlink.app.diagnostics

import android.app.ActivityManager
import android.content.Context
import com.carlink.core.diagnostics.LogMasking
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
    private const val TIMEOUT_MS = 8_000L

    /** The buffer sets to try, most useful first: `crash` holds the stacks but is refused on some ROMs. */
    private val BUFFERS = listOf(listOf("-b", "main", "-b", "system", "-b", "crash"), emptyList())

    /** The titled block for the shared log. */
    fun block(context: Context): String {
        val result = runCatching { dump() }
        return format(processes(context), result.getOrNull(), result.exceptionOrNull()?.let { "${it.javaClass.simpleName}: ${it.message}" })
    }

    /** Pure formatting, for tests: [lines] null means logcat could not be read ([error] says why). */
    internal fun format(processes: List<String>, lines: List<String>?, error: String? = null): String = buildString {
        appendLine("System log (logcat): CarLink's own lines only, both processes. Android does not let an app")
        appendLine("read the system's lines (freeze reports, the low-memory killer), so those are not here.")
        appendLine("Running now: ${processes.ifEmpty { listOf("unknown") }.joinToString(", ")}")
        appendLine()
        when {
            lines == null -> appendLine("(could not read logcat${error?.let { ": $it" } ?: ""})")
            else -> when (val kept = lines.filter { it.isNotBlank() && !noise(it) }.takeLast(MAX_LINES)) {
                emptyList<String>() -> appendLine("(empty)")
                else -> kept.forEach { appendLine(LogMasking.mask(it)) }
            }
        }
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

    private fun dump(): List<String> {
        var last: List<String> = emptyList()
        for (buffers in BUFFERS) {
            val (lines, exit) = run(listOf("logcat", "-d", "-v", "threadtime") + buffers)
            if (exit == 0) return lines
            last = lines
        }
        return last
    }

    /** Runs [command] and keeps its last [MAX_LINES] lines; gives up after [TIMEOUT_MS]. Exit is null on a timeout. */
    private fun run(command: List<String>): Pair<List<String>, Int?> {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val out = ArrayDeque<String>()
        val reader = Thread({
            runCatching {
                process.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(out) {
                        out.addLast(line)
                        if (out.size > MAX_LINES) out.removeFirst()
                    }
                }
            }
        }, "carlink-logcat-dump").apply { isDaemon = true; start() }
        reader.join(TIMEOUT_MS)
        val exit = runCatching { process.exitValue() }.getOrNull()
        if (exit == null) process.destroy()
        reader.join(500)
        return synchronized(out) { out.toList() } to exit
    }
}
