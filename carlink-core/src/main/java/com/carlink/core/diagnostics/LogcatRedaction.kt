package com.carlink.core.diagnostics

/**
 * The filter for lines taken from logcat before they go into a shared log.
 *
 * The engines redact a line when they write it to their journal (DiPlay's `DiagnosticRedactor`,
 * DiAuto's `DiagnosticReportRedactor`); logcat gets the same line before that step, so [LogMasking]
 * alone (addresses and `password=` values) is not enough there. This applies both engines' rules:
 *
 * - a line DiPlay would never export is dropped whole: secret words, `name=` / `name:`, and the
 *   private `PHONE ` / `TRACE ` lines;
 * - the network name after `SSID=` / `SSID:` is masked and the line kept, as DiAuto does (whether a
 *   name existed is the evidence); any other mention of an SSID drops the line;
 * - IPv4 and IPv6 addresses and long hex identifiers are masked;
 * - phone names are masked: the ones passed in (paired and known phones) wherever they appear, and
 *   whatever stands where DiAuto's Bluetooth lines print a name;
 * - a line is cut at [MAX_LINE_CHARS].
 *
 * A crash is what the logcat block is for, so a stack frame (`at package.Class.method(File.kt:12)`)
 * and a native crash's `pid: …, tid: …, name: <thread>` header are kept whatever words they hold:
 * neither carries anything of the driver's.
 */
object LogcatRedaction {
    const val MAX_LINE_CHARS = 1_000

    // Not inside words that are not secrets: "token" in BadTokenException and "pass" in "passed" or "bypass" dropped
    // the line that names a crash. Still matched inside names: mPassword, wifiPsk, authToken.
    private val secret = Regex("(?i)((?<!by|com)pass(?!ed|ing|age|enger|ive|through|thru|port)(word|phrase|wd)?|psk|token(?!exception)|private.?key|pre.?shared.?key|wpa.?key|certificate(?!exception)|pair.?record|body=|payload=|hex=)")
    private val namedDevice = Regex("(?i)name\\s*[=:]")
    private val stackFrame = Regex("""^\s*at [\w.$<>-]+\([^()]*\)\s*$""")
    private val crashHeader = Regex("""pid: \d+, tid: \d+, name: """)

    private val ssidKey = Regex("(?i)\\bssid\\s*[=:]\\s*")
    private val bssidWord = Regex("(?i)\\bbssid\\b")

    private val identifier = Regex("(?i)\\b[0-9a-f]{24,}\\b|\\b[0-9a-f]{8}-[0-9a-f-]{27,}\\b|\\b[0-9a-f]{8}-[0-9a-f]{16}\\b")
    private val ipv4 = Regex("(?<![0-9.])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?![0-9])")
    // Bounded on both sides so a C++ symbol in a native backtrace ("android::Looper::pollOnce") is left alone.
    private const val H = "[0-9a-f]{1,4}"
    private val ipv6 = Regex("(?i)(?<![\\w:.])(?:(?:$H:){7}$H|$H(?::$H)*::(?:$H(?::$H)*)?|::$H(?::$H)*)(?:%[a-z0-9_.-]+)?(?![\\w:])")

    /**
     * A failure's own text: masked, but never dropped for a word it holds ("a network with a password" is
     * the reason itself). The engines' texts put a name only where [LogMasking] looks for one.
     */
    fun detail(text: String, names: LogMasking.Names): String = numbers(LogMasking.mask(names.hide(text)))

    /** IP addresses and long identifiers masked, nothing else. */
    fun numbers(text: String) = text.replace(identifier, "[identifier]").replace(ipv4, "[ip]").replace(ipv6, "[ip]")

    /**
     * [line] made safe to share, or null when it must not be shared at all. [names] are phone names
     * known on this stereo; each is masked wherever it appears.
     */
    fun redact(line: String, names: Collection<String> = emptyList()): String? = redact(line, LogMasking.Names(names))

    /** The same with [names] prepared once, for many lines. */
    fun redact(line: String, names: LogMasking.Names): String? {
        val text = line.substringAfter(": ", line) // the message after logcat's "… I Tag  : "
        if (stackFrame.matches(text)) return line.take(MAX_LINE_CHARS)
        val crash = crashHeader.containsMatchIn(line)
        if (line.contains("TRACE ") || line.contains("PHONE ")) return null
        if (secret.containsMatchIn(line)) return null
        if (!crash && namedDevice.containsMatchIn(line)) return null
        var out = LogMasking.maskNetworkNames(line)
        if (out.replace(bssidWord, "").replace(ssidKey, "").contains("ssid", ignoreCase = true)) return null
        out = numbers(LogMasking.mask(names.hide(out)))
        return out.take(MAX_LINE_CHARS)
    }
}
