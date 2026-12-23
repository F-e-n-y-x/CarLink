package com.carlink.app.diagnostics

import android.content.Context
import com.carlink.core.connection.DeviceEnvironment
import com.carlink.core.detect.ExternalBluetoothProbe
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.diagnostics.LogMasking
import com.carlink.core.perf.Perf
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Where a connection-log line came from. */
enum class LogSource { CARPLAY, ANDROID_AUTO, CARLINK }

/**
 * One line of the combined connection log. [level] is V/D/I/W/E/A when the source records it.
 * [earlier]: written before CarLink's present process began, so older than its lines whatever its date says.
 */
data class LogLine(val timeMillis: Long, val source: LogSource, val level: Char?, val text: String, val earlier: Boolean = false) {
    val isProblem: Boolean get() = level == 'E' || level == 'A' || level == 'W'
}

/**
 * The combined connection log Diagnostics shows: DiAuto's journal (written by the `:aa`
 * process to `files/diagnostics/`), DiPlay's session log (`files/logs/diplay.log`) and
 * CarLink's own [EventLog]. All three files belong to this app, so the main process reads them
 * directly. Call [read] and [export] off the main thread.
 */
object ConnectionLog {
    /** Lines kept per source; the screen shows the newest first. */
    const val LINES_PER_SOURCE = 400
    private const val TAIL_BYTES = 192 * 1024L

    fun diAutoFiles(context: Context): List<File> =
        File(context.filesDir, "diagnostics").let { listOf(File(it, "previous.log"), File(it, "current.log")) }

    fun diPlayFiles(context: Context): List<File> =
        File(context.filesDir, "logs").let { listOf(File(it, "previous.log"), File(it, "diplay.log")) }

    /**
     * The shared file reaches further back than the screen: a long session after a failed try
     * (stats every 5 s) used to push the try out of the 400 lines, and each DiPlay run is its own
     * archive (`previous-N.log`, oldest = highest N), so earlier runs were never read at all.
     */
    const val EXPORT_LINES_PER_SOURCE = 20_000
    private const val EXPORT_TAIL_BYTES = 2 * 1024 * 1024L
    private const val EXPORT_WINDOW_MILLIS = 24 * 60 * 60 * 1000L
    private val DIPLAY_ARCHIVE = Regex("""previous(?:-(\d+))?\.log""")

    /** Every DiPlay run file written in the last [EXPORT_WINDOW_MILLIS], oldest first, `diplay.log` last. */
    fun diPlayRuns(context: Context, now: Long = System.currentTimeMillis()): List<File> {
        val dir = File(context.filesDir, "logs")
        val archives = dir.listFiles().orEmpty()
            .mapNotNull { f -> DIPLAY_ARCHIVE.matchEntire(f.name)?.let { f to (it.groupValues[1].toIntOrNull() ?: 1) } }
            .sortedByDescending { it.second }.map { it.first }
        return (archives + File(dir, "diplay.log")).filter { it.isFile && it.lastModified() >= now - EXPORT_WINDOW_MILLIS }
    }

    /** A cheap fingerprint of the engine log files, to skip re-reading when nothing changed. */
    fun stamp(context: Context): Long =
        (diAutoFiles(context) + diPlayFiles(context)).fold(17L) { acc, f -> acc * 31 + f.length() * 7 + f.lastModified() }

    /** Each engine's recent lines, oldest first: DiAuto, then DiPlay. */
    fun readEngines(
        context: Context,
        diPlay: List<File> = diPlayFiles(context),
        bytes: Long = TAIL_BYTES,
        keep: Int = LINES_PER_SOURCE,
    ): List<List<LogLine>> = listOf(
        parseDiAuto(diAutoFiles(context).flatMap { tail(it, bytes) }).takeLast(keep),
        diPlay.flatMap { file -> parseDiPlay(tail(file, bytes), file.lastModified()) }.takeLast(keep),
    )

    /** CarLink's own events as log lines, oldest first. */
    fun events(entries: List<EventLog.Entry>, keep: Int = LINES_PER_SOURCE): List<LogLine> =
        entries.takeLast(keep).map { LogLine(it.timeMillis, LogSource.CARLINK, null, "${it.tag}: ${it.message}") }

    private fun events(events: Events, keep: Int = LINES_PER_SOURCE): List<LogLine> =
        (events(events.earlier, keep).map { it.copy(earlier = true) } + events(events.current, keep)).takeLast(keep)

    /** Every source merged, newest first. */
    fun read(context: Context, entries: List<EventLog.Entry> = EventLog.entries.value): List<LogLine> {
        val events = events(context, entries)
        return merge(*(readEngines(context).map { markEarlier(it, events) } + listOf(events(events))).toTypedArray())
    }

    /** CarLink's events in the order they were written: those of [earlier] processes, then this one's ([current]). */
    class Events(val earlier: List<EventLog.Entry>, val current: List<EventLog.Entry>)

    /**
     * The in-memory events start at this process's start; a report filed after a restart (the
     * ignition was off) needs the earlier ones from `files/logs/carlink*.log` too.
     */
    fun events(context: Context, entries: List<EventLog.Entry>, first: EventLog.Entry? = EventLog.firstSaved): Events {
        val dir = File(context.filesDir, "logs")
        val newest = File(dir, "carlink.log")
        val (older, newer) = listOf(File(dir, "carlink.previous.log"), newest).map { tail(it).mapNotNull(::parseSaved) }
        return split(older + newer, entries, first) {
            // This process wrote more than is read. Began in the newest file: the older one is not its own.
            val head = "${first?.timeMillis} [${first?.tag}]"
            val inNewest = runCatching { newest.useLines { lines -> lines.any { it.startsWith(head) && same(parseSaved(it), first) } } }.getOrDefault(false)
            if (inNewest) older.size else 0
        }
    }

    /** [saved] is [entry] as the file holds it: its first line, masked once more. */
    private fun same(saved: EventLog.Entry?, entry: EventLog.Entry?) = saved != null && entry != null &&
        saved.timeMillis == entry.timeMillis && saved.tag == entry.tag && saved.message == LogMasking.mask(entry.message.substringBefore('\n').trimEnd())

    /**
     * [saved] is the end of the file, [memory] this process's newest entries, most of which are in the file too;
     * [first] is the first one it wrote there. Told apart by the entries themselves, not by time: a stereo that
     * starts in 1970 and gets the time later would lose the earlier entries, or this process's own.
     * [outOfReach] says where in [saved] this process begins when it wrote so much that [first] is not in it.
     */
    internal fun split(saved: List<EventLog.Entry>, memory: List<EventLog.Entry>, first: EventLog.Entry?, outOfReach: () -> Int = { 0 }): Events {
        val inFile = memory.firstNotNullOfOrNull { m -> saved.indexOfLast { same(it, m) }.takeIf { it >= 0 } }
        val started = first?.let { f -> saved.indexOfLast { same(it, f) } } ?: -1
        val from = when {
            started >= 0 -> started
            inFile == null -> saved.size // nothing of this process is written yet
            first != null -> outOfReach()
            else -> inFile
        }
        return Events(saved.subList(0, from), saved.subList(from, maxOf(from, inFile ?: saved.size)) + memory)
    }

    /**
     * An engine's [lines], in the order it wrote them, with those from before this process marked. Only the date
     * tells, so where the clock went back since the earlier [events] the place where it jumped back tells too.
     */
    internal fun markEarlier(lines: List<LogLine>, events: Events, now: Long = System.currentTimeMillis()): List<LogLine> {
        val before = events.earlier.maxOfOrNull { it.timeMillis } ?: return lines
        val start = events.current.minOfOrNull { it.timeMillis } ?: return lines
        // How far this process came on a clock behind the earlier dates; after that it was set right, or still is behind.
        val behind = (events.current.map { it.timeMillis } + now).filter { it in start..before }.maxOrNull()?.plus(CLOCK_SLACK_MILLIS) ?: before
        val lastForeign = lines.indexOfLast { it.timeMillis <= before && it.timeMillis !in start - CLOCK_SLACK_MILLIS..behind }
        val jumpBack = if (start > before) -1 else (lines.lastIndex downTo 1).firstOrNull { i ->
            lines[i - 1].timeMillis - lines[i].timeMillis > CLOCK_JUMP_MILLIS && lines[i].timeMillis in start - CLOCK_SLACK_MILLIS..behind
        } ?: -1
        val from = maxOf(lastForeign + 1, jumpBack)
        return lines.mapIndexed { i, line -> if (i < from) line.copy(earlier = true) else line }
    }

    /** An engine can write a little before CarLink's first event, and on after its last one before the clock is set. */
    private const val CLOCK_SLACK_MILLIS = 10 * 60 * 1000L
    /** Lines of two threads can stand a moment out of order; more than this is the clock. */
    private const val CLOCK_JUMP_MILLIS = 2_000L

    /** One `carlink.log` line, "epochMillis [tag] message" (EventLog.add), or null. */
    fun parseSaved(line: String): EventLog.Entry? {
        val match = SAVED_LINE.matchEntire(line.trimEnd()) ?: return null
        return EventLog.Entry(match.groupValues[1].toLongOrNull() ?: return null, match.groupValues[2], LogMasking.mask(match.groupValues[3]))
    }

    // Few digits: a stereo without a clock battery writes in January 1970 until it gets the time.
    private val SAVED_LINE = Regex("""^(\d{4,})\s+\[([^\]]*)]\s?(.*)$""")

    /** Merges sources given oldest first into one list, newest first: this process's lines, then the earlier ones; same-millisecond lines keep their order reversed. */
    fun merge(vararg sources: List<LogLine>): List<LogLine> =
        sources.toList().flatMap { it.asReversed() }.sortedWith(compareBy<LogLine> { it.earlier }.thenByDescending { it.timeMillis })

    /**
     * DiAuto: "<epoch millis> [<android.util.Log priority>] <message>", already redacted by
     * DiAuto; addresses are masked again in case an older build wrote the file.
     */
    fun parseDiAuto(lines: List<String>): List<LogLine> = lines.mapNotNull { raw ->
        val match = DIAUTO_LINE.matchEntire(raw.trimEnd()) ?: return@mapNotNull null
        val time = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
        val level = when (match.groupValues[2].toIntOrNull()) {
            2 -> 'V'; 3 -> 'D'; 4 -> 'I'; 5 -> 'W'; 6 -> 'E'; 7 -> 'A'
            else -> null
        }
        LogLine(time, LogSource.ANDROID_AUTO, level, LogMasking.mask(match.groupValues[3]))
    }

    /**
     * DiPlay: a header "DiPlay log started yyyy-MM-dd HH:mm:ss.SSS …", then "HH:mm:ss.SSS  <message>".
     * Lines carry only the time of day, so the date comes from the header (or the file's
     * modification time) and moves on a day when the clock wraps past midnight.
     */
    fun parseDiPlay(lines: List<String>, fileModified: Long): List<LogLine> {
        val header = lines.firstNotNullOfOrNull { DIPLAY_HEADER.find(it) }
        val day = Calendar.getInstance()
        val start = header?.let { runCatching { headerFormat().parse(it.groupValues[1]) }.getOrNull() }
        day.time = start ?: Date(if (fileModified > 0) fileModified else System.currentTimeMillis())
        day.set(Calendar.HOUR_OF_DAY, 0); day.set(Calendar.MINUTE, 0); day.set(Calendar.SECOND, 0); day.set(Calendar.MILLISECOND, 0)
        var lastTime = -1L
        val out = ArrayList<LogLine>(lines.size)
        for (raw in lines) {
            val match = DIPLAY_LINE.matchEntire(raw.trimEnd()) ?: continue
            val (h, m, s, ms) = match.destructured
            var time = day.timeInMillis + ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + ms.toLong()
            if (lastTime >= 0 && time < lastTime - 60 * 60 * 1000) {
                day.add(Calendar.DAY_OF_MONTH, 1)
                time += 24 * 60 * 60 * 1000L
            }
            lastTime = time
            val message = match.groupValues[5]
            out += LogLine(time, LogSource.CARPLAY, diPlayLevel(message), LogMasking.mask(message))
        }
        return out
    }

    private fun diPlayLevel(message: String): Char? {
        val lower = message.lowercase(Locale.ROOT)
        return when {
            // DiPlay's 10 s wired io summary: an idle iAP2 control read times out every 100 ms in a
            // healthy session (issue #5 reports were all such lines). Only a failure or end is a problem.
            "wired io " in lower -> when {
                "result=failed" in lower -> 'E'
                "result=ended" in lower -> 'W'
                else -> null
            }
            "error" in lower || "failed" in lower || "exception" in lower -> 'E'
            "warn" in lower || "timeout" in lower || "timed out" in lower -> 'W'
            else -> null
        }
    }

    /** The last [TAIL_BYTES] of a file as lines (the first, likely partial, line dropped). */
    internal fun tail(file: File, bytes: Long = TAIL_BYTES): List<String> = runCatching {
        if (!file.isFile) return emptyList()
        RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            val start = (length - bytes).coerceAtLeast(0)
            raf.seek(start)
            val bytes = ByteArray((length - start).toInt())
            raf.readFully(bytes)
            val lines = String(bytes, Charsets.UTF_8).lines()
            // Keep DiPlay's header even when the tail starts mid-file: it carries the date.
            if (start > 0) lines.drop(1) else lines
        }
    }.getOrDefault(emptyList())

    /** One plain-text report of every line, oldest first, for sharing. */
    fun format(lines: List<LogLine>, header: String): String = buildString {
        appendLine(header)
        appendLine()
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        for (line in lines.sortedWith(compareByDescending<LogLine> { it.earlier }.thenBy { it.timeMillis })) {
            append(time.format(Date(line.timeMillis))).append("  ")
            append(sourceTag(line.source)).append(' ')
            append(line.level ?: '-').append("  ")
            appendLine(line.text)
        }
    }

    /**
     * The Bluetooth facts at the top of the shared log: the driver's choice and route, the cheap facts
     * read now, then the cached probe labelled with its age (its log line may predate network time, #109).
     */
    fun bluetoothBlock(choice: String, now: String, live: String, snapshotAgeMillis: Long, snapshot: String): String {
        val age = snapshotAgeMillis.coerceAtLeast(0) / 1000
        val ago = if (age < 120) "$age s" else "${age / 60} min"
        return "$choice\nBluetooth now ($now): $live\nProbe snapshot below: taken $ago before sharing\n$snapshot"
    }

    /** The shared log's header followed by the probe's block. */
    fun withProbe(header: String, probeBlock: String): String = "$header\n\n$probeBlock"

    fun sourceTag(source: LogSource): String = when (source) {
        LogSource.CARPLAY -> "CP"
        LogSource.ANDROID_AUTO -> "AA"
        LogSource.CARLINK -> "CL"
    }

    /**
     * Writes the combined log into the shared cache folder and returns it (see CarLinkFileProvider).
     * The summary ([LogSummary]) comes first, right after the version line.
     * The car stereo's Bluetooth probe follows as one block: it says which external
     * module route a stereo needs (design/EXTERNAL_BLUETOOTH.md).
     */
    fun export(context: Context, header: String): File {
        val dir = File(context.cacheDir, CarLinkFileProvider.SHARED_DIR).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val stereo = runCatching {
            val snapshot = ExternalBluetoothProbe.await(context)
            val live = runCatching { ExternalBluetoothProbe.live(context).formatLive() }.getOrElse { "failed (${it.javaClass.simpleName})" }
            bluetoothBlock(DeviceEnvironment.bluetoothChoice(context, snapshot), headerFormat().format(Date()), live,
                android.os.SystemClock.elapsedRealtime() - snapshot.takenAtMillis, snapshot.format())
        }.getOrElse { "External Bluetooth probe: failed (${it.message})" }
        // Device facts and experiment states, for scripts/perf/analyze.py (docs/perf/LEDGER.md).
        val perf = runCatching { Perf.exportBlock(context) }.getOrElse { "PERF caps failed (${it.javaClass.simpleName})" }
        // CarLink's own logcat last: it shows a crash or freeze the journals above cannot (OwnLogcat).
        val private = PrivateNames.read(context)
        val hide = private.mask
        val logcat = runCatching { OwnLogcat.block(context, private) }.getOrElse { "System log (logcat): failed (${it.javaClass.simpleName})" }
        // Reaching back through the last day's DiPlay runs, up to EXPORT_LINES_PER_SOURCE per source.
        val saved = events(context, EventLog.entries.value)
        val (androidAuto, carPlay) = readEngines(context, diPlayRuns(context), EXPORT_TAIL_BYTES, EXPORT_LINES_PER_SOURCE).map { markEarlier(it, saved) }
        val carLink = events(saved, EXPORT_LINES_PER_SOURCE)
        val summary = runCatching { LogSummaryReader.block(context, private, saved, carLink, carPlay, androidAuto, logcat) }
            .getOrElse { "Summary: failed (${it.javaClass.simpleName})" }
        return File(dir, "carlink-connection-log-$stamp.txt").apply {
            val lines = merge(androidAuto, carPlay, withoutProbeRepeats(carLink, stereo)).map { it.copy(text = hide.hide(it.text)) }
            writeText(format(lines, withProbe("$header\n\n$summary", "$stereo\n\n$perf")) + "\n" + logcat)
        }
    }

    /** The probe writes its whole block to the log too; where that is word for word the one [atTop], its first line is enough. */
    internal fun withoutProbeRepeats(lines: List<LogLine>, atTop: String): List<LogLine> = lines.map { line ->
        val detail = line.text.substringAfter('\n', "")
        if ("External Bluetooth probe: " in line.text.substringBefore('\n') && detail.isNotEmpty() && atTop.endsWith("\n$detail"))
            line.copy(text = line.text.substringBefore('\n') + " (details as in the probe snapshot at the top)")
        else line
    }

    /**
     * Copy full log: a clipboard clip holds at most [CLIP_MAX_CHARS] (it travels through one 1 MB Binder
     * transaction), so a longer log keeps its head (versions, summary, stereo probe) and its newest lines.
     */
    fun clip(text: String): String = if (text.length <= CLIP_MAX_CHARS) text
        else text.take(CLIP_HEAD_CHARS) + "\n…\n" + text.takeLast(CLIP_MAX_CHARS - CLIP_HEAD_CHARS)

    const val CLIP_MAX_CHARS = 300_000
    const val CLIP_HEAD_CHARS = 12_000

    private fun headerFormat() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    // DiAuto prefixes the logging thread's id ("[2] ") to each message; it is noise here.
    private val DIAUTO_LINE = Regex("(\\d{4,})\\s+\\[(\\d)]\\s?(?:\\[\\d+]\\s)?(.*)")
    private val DIPLAY_LINE = Regex("(\\d{2}):(\\d{2}):(\\d{2})\\.(\\d{3})\\s+(.*)")
    private val DIPLAY_HEADER = Regex("DiPlay log started (\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3})")
}
