package com.carlink.app.diagnostics

import com.carlink.core.connection.FailureReason
import com.carlink.core.connection.ProgressStage
import com.carlink.core.connection.TryRecord
import com.carlink.core.connection.TryResult
import com.carlink.core.connection.retryText
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.detect.InstalledApp
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.diagnostics.LogcatRedaction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The plain-English summary at the top of the shared log: what a maintainer used to ask for with
 * ADB commands. Everything here is pure, for tests; [LogSummaryReader] reads the stereo.
 */
object LogSummary {
    /** Copy full log keeps the file's first [ConnectionLog.CLIP_HEAD_CHARS]: the summary always fits in them. */
    const val MAX_LINES = 40
    private const val MAX_LINE_CHARS = 240
    const val MAX_CHARS = MAX_LINES * (MAX_LINE_CHARS + 1)
    const val MAX_TRIES = 10
    private const val MAX_EXITS = 5
    private const val SETTINGS_LINE_CHARS = 200
    private const val MAX_SETTINGS_LINES = 6

    /** The finished block. Every line goes through [GitHubIssueReport.clean], without what [hide] knows; too much of anything is cut, never the file. */
    fun compose(parts: List<List<String>>, hide: PrivateNames): String {
        val lines = parts.flatten().map { line ->
            val clean = GitHubIssueReport.clean(line, hide.secrets).replace('\n', ' ')
            if (clean.length > MAX_LINE_CHARS) clean.take(MAX_LINE_CHARS - 1) + "…" else clean
        }
        return (listOf("===== Summary =====") + lines.take(MAX_LINES - 2) + "===== End of summary =====").joinToString("\n")
    }

    // ---- 1. The stereo -------------------------------------------------------------------

    /** The Android version each API level really is. */
    private val RELEASES = mapOf(25 to "7.1", 26 to "8.0", 27 to "8.1", 28 to "9", 29 to "10", 30 to "11", 31 to "12", 32 to "12",
        33 to "13", 34 to "14", 35 to "15", 36 to "16", 37 to "17")

    fun stereo(release: String, sdk: Int, model: String, chip: String): List<String> {
        val real = RELEASES[sdk]
        val claimed = release.trim().substringBefore('.').toIntOrNull()
        val falseVersion = real != null && claimed != null && claimed != real.substringBefore('.').toInt()
        return listOf(
            if (falseVersion) "Android: says $release, but its API level is $sdk, so it is really Android $real. The stereo reports a false version."
            else "Android: ${release.ifBlank { "unknown" }} (API level $sdk)",
            "Stereo: ${model.ifBlank { "unknown" }}, chip ${chip.ifBlank { "unknown" }}",
        )
    }

    // ---- 2. Connection tries -------------------------------------------------------------

    /** A try as the summary lists it: finished ([record]), blocked before it started, or without a recorded end. */
    data class Try(
        val startMillis: Long,
        val engine: Engine,
        val transport: Transport,
        val where: String,
        val record: TryRecord? = null,
        /** Why it could not start, in words. */
        val blocked: String? = null,
        /** For a try without a [record]: the furthest step and first picture its lines show. */
        val stage: ProgressStage = ProgressStage.WAITING_FOR_PHONE,
        val pictureMillis: Long? = null,
        /** The step comes from [TryRecord], not from lines that need not name the furthest one. */
        val exactStage: Boolean = false,
        /** Still running: the last try of the process that makes the log, without an end. */
        val current: Boolean = false,
    )

    private const val ENGINE = "(CARPLAY|ANDROID_AUTO)"
    private val START = Regex("^start $ENGINE (USB|WIRELESS) .*#s(\\d+)$")
    private val SESSION = Regex("#s(\\d+)$")
    private val STARTING = Regex("^$ENGINE starting on (\\w+) \\(attempt")
    private val BLOCKED = Regex("^$ENGINE blocked(?: on (\\w+))?: (.*?)(?: #s\\d+)?$")
    private val CONNECTED = Regex("^$ENGINE connected on \\w+ in (\\d+) ms")
    private val AT_STAGE = Regex("^$ENGINE (?:retrying|stuck) at (\\w+)")
    private val FAILED = Regex("^$ENGINE (?:on \\w+ )?failed(?:: (\\w+)| \\((\\w+))(?:(?: \\(|: )(.*?)\\)|\\))?(?:; trying \\w+)?(?: #s\\d+)?$")
    private val RECOVERY = Regex("^wireless recovery in \\d+s after (\\w+) \\((.*)\\)")
    private val ENDED = Regex("^$ENGINE session ended( by the driver)?")

    /**
     * The tries in CarLink's own events, given in the order they were written. A [TryRecord] line says
     * it all; the other lines cover what has none: a start that was blocked, a try CarLink died in,
     * one still running, and logs from before the record existed. A new process begins at [current].
     */
    fun tries(earlier: List<EventLog.Entry>, current: List<EventLog.Entry> = emptyList()): List<Try> =
        triesOf(earlier, current = false) + triesOf(current, current = true)

    private fun triesOf(events: List<EventLog.Entry>, current: Boolean): List<Try> {
        val out = ArrayList<Try>()
        var open: Try? = null
        var openSession = 0
        var transport: Transport? = null
        var blockedIn: String? = null // session, engine and path of the last blocked start
        fun close() { open?.let { out += it }; open = null }
        fun end(at: Long, result: TryResult, reason: String? = null, detail: String? = null) {
            val o = open ?: return
            if (o.record != null) return
            open = o.copy(record = TryRecord(o.engine, o.transport, o.where, o.stage, (at - o.startMillis).coerceAtLeast(0), o.pictureMillis, result,
                FailureReason.entries.firstOrNull { it.name == reason }, detail?.ifEmpty { null }))
        }
        for (e in events) {
            if (e.tag != "CarLink") continue
            val text = e.message
            TryRecord.parse(text)?.let { r ->
                open = null // the lines it was put together from say the same
                out += Try(e.timeMillis - r.millis, r.engine, r.transport, r.where, r, exactStage = true)
            } ?: START.find(text)?.let {
                transport = Transport.valueOf(it.groupValues[2])
                blockedIn = null
                // Session numbers begin again with the process: a lower one means the try's own process is gone.
                if (it.groupValues[3].toInt() > openSession) end(e.timeMillis, TryResult.STOPPED) else close()
            }
            ?: STARTING.find(text)?.let {
                end(e.timeMillis, TryResult.RETRIED)
                close()
                openSession = SESSION.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val where = it.groupValues[2]
                open = Try(e.timeMillis, Engine.valueOf(it.groupValues[1]), if (where == "USB") Transport.USB else Transport.WIRELESS, where)
            } ?: BLOCKED.find(text)?.let {
                end(e.timeMillis, TryResult.STOPPED)
                close()
                val where = it.groupValues[2]
                val start = "${SESSION.find(text)?.value} ${it.groupValues[1]} $where"
                // The same start, checked again because a network changed: one try, with what blocks it now.
                if (start == blockedIn && out.lastOrNull()?.blocked != null) out[out.lastIndex] = out.last().copy(blocked = blockedText(it.groupValues[3]))
                else out += Try(e.timeMillis, Engine.valueOf(it.groupValues[1]), if (where == "USB") Transport.USB else transport ?: Transport.WIRELESS, where,
                    blocked = blockedText(it.groupValues[3]))
                blockedIn = start
            } ?: CONNECTED.find(text)?.let { m -> open = open?.let { it.copy(pictureMillis = it.pictureMillis ?: m.groupValues[2].toLong()) } }
            ?: AT_STAGE.find(text)?.let { m ->
                val stage = ProgressStage.entries.firstOrNull { it.name == m.groupValues[2] && it != ProgressStage.PHONE_NOT_ANSWERING }
                open = open?.let { if (stage != null && stage > it.stage) it.copy(stage = stage) else it }
            } ?: FAILED.find(text)?.let { end(e.timeMillis, if ("; trying " in text) TryResult.RETRIED else TryResult.FAILED, it.groupValues[2] + it.groupValues[3], it.groupValues[4]) }
            ?: RECOVERY.find(text)?.let { end(e.timeMillis, TryResult.RETRIED, it.groupValues[1], it.groupValues[2]) }
            ?: ENDED.find(text)?.let { end(e.timeMillis, if (it.groupValues[2].isEmpty()) TryResult.PHONE_LEFT else TryResult.DRIVER) }
            ?: if (text.startsWith("driver disconnect")) end(e.timeMillis, TryResult.DRIVER) else Unit
        }
        // Only the last one can still run, and only in the process that is asking.
        if (current && open?.record == null) open = open?.copy(current = true)
        close()
        return out
    }

    /** "[PHONE_NOT_PAIRED, WIFI_OFF]" as "phone not paired, wifi off"; a sentence stays as it is. */
    private fun blockedText(problems: String) = if (!problems.startsWith("[")) problems
        else problems.trim('[', ']').lowercase(Locale.ROOT).replace('_', ' ')

    /**
     * The last [MAX_TRIES] tries, newest first; the same outcome several times in a row is one line.
     * [processAge]: how long this process runs; a running try's age is only told when it fits (the clock may have been set since).
     */
    fun tryLines(tries: List<Try>, processAge: Long, now: Long, zone: TimeZone, hide: PrivateNames): List<String> {
        if (tries.isEmpty()) return listOf("Connection tries: none in this log")
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = zone }
        val groups = ArrayList<MutableList<Try>>() // newest first
        for (t in tries.asReversed()) {
            if (groups.lastOrNull()?.first()?.let { sameOutcome(it, t) } == true) groups.last() += t else groups += mutableListOf(t)
        }
        return listOf("Last connection tries, newest first (${tries.size} in this log):") + groups.take(MAX_TRIES).map { same ->
            val t = same.first()
            "  ${time.format(Date(t.startMillis))}  ${engineName(t.engine)} ${methodName(t)}" +
                (if (same.size > 1) " (×${same.size} since ${time.format(Date(same.last().startMillis))})" else "") + ": ${outcome(t, processAge, now, hide)}"
        }
    }

    private fun sameOutcome(a: Try, b: Try): Boolean = a.engine == b.engine && a.transport == b.transport && a.where == b.where &&
        if (a.blocked != null || b.blocked != null) a.blocked == b.blocked
        else a.record != null && b.record != null && a.record.pictureMillis == null && b.record.pictureMillis == null &&
            a.record.result == b.record.result && a.record.reason == b.record.reason && a.record.stage == b.record.stage

    private fun outcome(t: Try, processAge: Long, now: Long, hide: PrivateNames): String {
        t.blocked?.let { return "NOT STARTED: ${safe(it, hide)}" }
        val r = t.record
        val step = (if (t.exactStage) "reached" else "reached at least") + " \"${stageName(r?.stage ?: t.stage, t.transport)}\""
        if (r == null) {
            val reached = t.pictureMillis?.let { "picture after ${duration(it)}" } ?: step
            val age = (now - t.startMillis).takeIf { it in 0..processAge }
            return if (t.current) "still running${age?.let { " after ${duration(it)}" } ?: ""}, $reached"
            else "NO END RECORDED, $reached; CarLink was closed, crashed or lost power during it"
        }
        val picture = r.pictureMillis
        val shown = if (picture != null) "picture after ${duration(picture)}, ended ${duration(r.millis - picture)} later"
            else "$step, ${duration(r.millis)}"
        val why = r.reason?.let { reason -> " $reason: ${r.detail?.let { safe(it, hide) } ?: reason.retryText(r.engine)}" } ?: ""
        return when (r.result) {
            TryResult.FAILED -> "FAILED, $shown;$why"
            TryResult.RETRIED -> if (picture != null) "DROPPED and tried again, $shown;$why" else "NO CONNECTION, tried again, $shown;$why"
            TryResult.RESTARTED -> "$shown; restarted by CarLink"
            TryResult.PHONE_LEFT -> "$shown; ended by the phone"
            TryResult.UNPLUGGED -> "$shown; the phone was unplugged"
            TryResult.DRIVER -> "$shown; stopped by the driver"
            TryResult.WIFI_OFF -> "$shown; Wi-Fi went off"
            TryResult.STOPPED -> "$shown; stopped by CarLink (another start or a switch)"
        }.trimEnd(';')
    }

    private fun safe(text: String, hide: PrivateNames): String = LogcatRedaction.detail(text, hide.mask)

    private fun engineName(engine: Engine) = if (engine == Engine.CARPLAY) "CarPlay" else "Android Auto"

    private fun methodName(t: Try) = when (t.where) {
        "USB" -> "by cable"
        "SELF_MODE" -> "on this screen"
        "WIFI_DIRECT" -> "wireless (Wi-Fi Direct)"
        "CAR_HOTSPOT" -> "wireless (car hotspot)"
        "SAME_WIFI" -> "wireless (same Wi-Fi)"
        "HEADUNIT_SERVER" -> "wireless (head unit server)"
        else -> if (t.transport == Transport.USB) "by cable" else "wireless"
    }

    private fun stageName(stage: ProgressStage, transport: Transport) = when (stage) {
        ProgressStage.WAITING_FOR_PHONE, ProgressStage.PHONE_NOT_ANSWERING -> "waiting for the phone"
        ProgressStage.HANDSHAKE -> if (transport == Transport.USB) "handshake" else "Bluetooth handshake"
        ProgressStage.JOINING_WIFI -> "phone joining the Wi-Fi"
        ProgressStage.STARTING_PROJECTION -> "starting the picture"
    }

    internal fun duration(millis: Long): String {
        val s = millis.coerceAtLeast(0) / 1000
        return when {
            s < 10 -> String.format(Locale.US, "%.1f s", millis.coerceAtLeast(0) / 1000.0)
            s < 120 -> "$s s"
            s < 7200 -> "${s / 60} min"
            else -> "${s / 3600} h ${s % 3600 / 60} min"
        }
    }

    // ---- 3. The phone --------------------------------------------------------------------

    /** Model and OS version of the last phone of each engine, from the engines' lines in [log] (newest first). */
    fun phones(log: List<LogLine>): List<String> {
        val known = Engine.entries.mapNotNull { engine ->
            val (model, os) = GitHubIssueReport.phoneFromLog(log, engine, 0) ?: return@mapNotNull null
            val name = model ?: "model unknown"
            "${engineName(engine)}: $name, " + if (engine == Engine.CARPLAY) "iOS ${os ?: "unknown"}" else "Android version not reported"
        }
        return listOf("Phone: " + known.joinToString("; ").ifEmpty { "none has connected in this log" })
    }

    // ---- 4. Settings ---------------------------------------------------------------------

    /**
     * The rows of [current] that differ from [defaults], as "name: value", both in the same order.
     * [androidAutoRead] false: Android Auto's own rows are missing from both, which is said, not taken for "unchanged".
     */
    fun settings(current: List<Pair<String, String>>, defaults: List<Pair<String, String>>, androidAutoRead: Boolean = true): List<String> {
        val notRead = if (androidAutoRead) "" else " (advanced Android Auto settings: not read, its process did not answer)"
        val standard = defaults.toMap()
        val changed = current.filter { (name, value) -> standard[name] != value }.map { (name, value) -> "$name: $value" }
        if (changed.isEmpty()) return listOf("Settings changed from their defaults: none$notRead")
        val lines = ArrayList<String>()
        for ((i, row) in changed.withIndex()) {
            if (lines.isNotEmpty() && lines.last().length + row.length + 2 <= SETTINGS_LINE_CHARS) lines[lines.lastIndex] += "; $row"
            else if (lines.size < MAX_SETTINGS_LINES) lines += "  $row"
            else { lines[lines.lastIndex] += "; and ${changed.size - i} more"; break }
        }
        return listOf("Settings changed from their defaults (${changed.size})$notRead:") + lines
    }

    // ---- 5. Wi-Fi ------------------------------------------------------------------------

    /** Null: Android did not say. [capabilities] is the joined network's entry in the last scan, [securityType] WifiInfo's (API 31+). */
    data class Wifi(
        val on: Boolean? = null,
        val joined: Boolean? = null,
        val frequencyMhz: Int? = null,
        val capabilities: String? = null,
        val securityType: Int? = null,
        val hotspotOn: Boolean? = null,
        val fiveGhz: Boolean? = null,
        val wifiDirect: Boolean? = null,
        /** CarLink skips Wi-Fi Direct here: this stereo refused it, or its system crashed on it. */
        val wifiDirectSkipped: Boolean = false,
    )

    fun wifi(w: Wifi): List<String> {
        fun say(value: Boolean?, yes: String, no: String) = when (value) { true -> yes; false -> no; null -> "unknown" }
        val network = when {
            w.joined == null -> "network unknown"
            !w.joined -> "not connected to a network"
            else -> "connected at ${w.frequencyMhz?.let { "$it MHz (${band(it)})" } ?: "an unknown frequency"}, security ${security(w.capabilities, w.securityType)}"
        }
        return listOf("Wi-Fi: ${say(w.on, "on", "off")}, $network; hotspot ${say(w.hotspotOn, "on", "off")}; 5 GHz ${say(w.fiveGhz, "supported", "not supported")}; " +
            "Wi-Fi Direct ${say(w.wifiDirect, "supported", "not supported")}" + if (w.wifiDirectSkipped && w.wifiDirect != false) " but it failed here, so CarLink skips it" else "")
    }

    private fun band(mhz: Int) = when { mhz < 3000 -> "2.4 GHz"; mhz < 5925 -> "5 GHz"; else -> "6 GHz" }

    /** What the network offers, which only the scan entry tells in full; else the type this screen joined with. */
    internal fun security(capabilities: String?, type: Int?): String {
        val c = capabilities?.uppercase(Locale.ROOT)
        if (!c.isNullOrEmpty()) return when {
            "EAP" in c -> "enterprise (802.1X)"
            "SAE" in c && "PSK" in c -> "mixed WPA2/WPA3"
            "SAE" in c -> "WPA3"
            "PSK" in c -> if ("WPA2" in c || "RSN" in c) "WPA2" else "WPA"
            "WEP" in c -> "WEP"
            "OWE" in c -> "open (encrypted, OWE)"
            else -> "open"
        }
        return when (type) { // WifiInfo.SECURITY_TYPE_*
            0 -> "open"
            1 -> "WEP"
            2 -> "WPA2 (if WPA3 is offered too is unknown)"
            4 -> "WPA3 (if WPA2 is offered too is unknown)"
            3, 5, 9 -> "enterprise (802.1X)"
            6 -> "open (encrypted, OWE)"
            else -> "unknown"
        }
    }

    // ---- 6. Other projection apps --------------------------------------------------------

    /** [apps] null: not checked. [running] and [stopped] are the packages Android said so about; the rest say nothing. */
    fun otherApps(apps: List<InstalledApp>?, running: Set<String> = emptySet(), stopped: Set<String> = emptySet()): List<String> = listOf(
        "Other CarPlay/Android Auto apps: " + when {
            apps == null -> "unknown"
            apps.isEmpty() -> "none found"
            else -> apps.joinToString("; ") { a ->
                listOfNotNull(a.packageName + (a.versionName?.let { " $it" } ?: ""), when (a.enabled) { true -> "enabled"; false -> "disabled"; null -> null },
                    if (a.packageName in running) "running" else if (a.packageName in stopped) "force-stopped" else null).joinToString(", ")
            }
        })

    // ---- 7. Why CarLink's processes ended ------------------------------------------------

    /** One ApplicationExitInfo: [reason] and [importance] are its raw numbers, [status] the signal or exit code. */
    data class Exit(val process: String, val timeMillis: Long, val reason: Int, val status: Int, val importance: Int)

    /** [exits] newest first; null before Android 11, which does not keep them: then nothing is said. */
    fun exits(exits: List<Exit>?, zone: TimeZone): List<String> {
        if (exits == null) return emptyList()
        if (exits.isEmpty()) return listOf("CarLink's processes ended before: none recorded")
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = zone }
        return listOf("CarLink's processes last ended, newest first:") + exits.take(MAX_EXITS).map { e ->
            val process = if (e.process.endsWith(":aa")) "Android Auto process" else if (':' in e.process) "process ${e.process.substringAfter(':')}" else "main process"
            "  ${time.format(Date(e.timeMillis))}  $process: ${exitReason(e.reason, e.status)}, while ${importance(e.importance)}"
        }
    }

    private fun exitReason(reason: Int, status: Int) = when (reason) { // ApplicationExitInfo.REASON_*
        1 -> "closed itself (code $status)"
        2 -> "killed by signal $status"
        3 -> "killed because memory was low"
        4 -> "CRASHED"
        5 -> "CRASHED in native code"
        6 -> "FROZE (not responding)"
        7 -> "failed to start"
        8 -> "a permission changed"
        9 -> "killed for using too much CPU or memory"
        10 -> "stopped by the user or an app update"
        11 -> "its Android user was stopped"
        12 -> "a process it depends on died"
        13 -> "killed by the system"
        14 -> "killed while frozen in the background"
        15 -> "its app or a component was changed"
        16 -> "the app was updated"
        else -> "reason unknown ($reason)"
    }

    private fun importance(value: Int) = when { // RunningAppProcessInfo.IMPORTANCE_*
        value <= 0 -> "in an unknown state"
        value <= 100 -> "on screen"
        value <= 125 -> "running a foreground service"
        value <= 200 -> "visible"
        value <= 230 -> "noticeable to the driver"
        value <= 300 -> "running a background service"
        else -> "in the background"
    } + " ($value)"

    // ---- 8. What the log covers ----------------------------------------------------------

    private val LOGCAT_TIME = Regex("(?m)^(\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2})\\.\\d{3} ")

    /** The first and last time of each source in the file. [logcat] is OwnLogcat's block. */
    fun coverage(carLink: List<LogLine>, carPlay: List<LogLine>, androidAuto: List<LogLine>, logcat: String, zone: TimeZone): List<String> {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = zone }
        fun span(name: String, lines: List<LogLine>) = "  $name: " + if (lines.isEmpty()) "no lines"
            else "${time.format(Date(lines.minOf { it.timeMillis }))} to ${time.format(Date(lines.maxOf { it.timeMillis }))} (${lines.size} lines)"
        val system = LOGCAT_TIME.findAll(logcat).map { it.groupValues[1] }.toList()
        return listOf("This log covers:", span("CL, CarLink", carLink), span("CP, CarPlay", carPlay), span("AA, Android Auto", androidAuto),
            "  System log (logcat): " + if (system.isEmpty()) "no lines" else "${system.first()} to ${system.last()} (${system.size} lines)")
    }
}
