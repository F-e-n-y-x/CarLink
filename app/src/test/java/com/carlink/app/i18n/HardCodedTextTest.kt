package com.carlink.app.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Texts a driver sees come from string resources (docs/TRANSLATING.md). This reads the Kotlin sources of
 * :app and :carlink-core and reports text literals that look visible. Logs, reports and previews are
 * English on purpose and not looked at; what is left and allowed is in [allowed], with the reason.
 */
class HardCodedTextTest {
    private val root = File(System.getProperty("carlink.repoRoot") ?: "..")

    /** File → literals that are not a driver's text, or that no language changes. */
    private val allowed: Map<String, Set<String>> = mapOf(
        // Android's names for windows and media sessions, in dumpsys and other apps' lists only.
        "CarLinkApplication.kt" to setOf("CarLink Android Auto", "CarLink CarPlay"),
        "switcher/ScreenDimmer.kt" to setOf("CarLink dimmer"),
        "switcher/OverlayWindows.kt" to setOf("CarLink switcher", "CarLink switcher panel", "CarLink switch prompt"),
        // Android's own value for an unknown network, compared with, never shown.
        "ui/home/HomeFlow.kt" to setOf("<unknown ssid>"),
        // A release's name.
        "update/ReleaseInfo.kt" to setOf("CarLink \$version"),
        // A failed download's cause for the log; the dialog has its own words (UpdateDialog).
        "update/UpdateHttp.kt" to setOf("updates use HTTPS only", "HTTP \${answer.code}"),
        // A source's name for the log (Diagnostics has DetectedTexts.kt), a comparison, and iOS's own name.
        "detect/PhoneFacts.kt" to setOf("setup choice", "name guess", "Bluetooth services", "phone's own report", "you chose", "android phone", "iOS \$it"),
        // Goes to the session log.
        "ui/HomeActivity.kt" to setOf("new intent"),
        // Commands to type on a computer, the same in every language.
        "ui/settings/StereoCarLinkDialog.kt" to setOf("adb shell pm enable com.syu.carlink", "adb shell pm disable-user --user 0 com.syu.carlink"),
        // Notice.detail, for the log; Home words the notice itself (Notices.kt).
        "connection/SessionManager.kt" to setOf("The phone has not answered for \${waited / 1000} s"),
    )

    /** Files of names, measured values and commands: nothing in them is a sentence for the driver. */
    private val names = setOf(
        "settings/CarBrand.kt", "ev/EvVehicle.kt", "detect/PhoneIdentity.kt", // car and phone models; "Other" and "Automatic" have texts
        "settings/RootMode.kt", "ev/BydCarData.kt", "ev/EnergyModel.kt", "ev/ProtoWriter.kt", // shell commands, checks
        "settings/WheelMediaLearning.kt", "settings/WifiEnvironment.kt", // a media session's name; Android's unknown network
    )

    /** Developers read these files' texts: the log, the log summary and the issue report. */
    private val english = setOf("diagnostics/", "ui/CarLinkViewModel.kt", "ui/LaunchIntoProjection.kt",
        "settings/CarPlaySoftwareVideo.kt", "detect/ExternalBluetoothProbe.kt", "detect/KindEvidence.kt")

    @Test fun noVisibleTextIsWrittenInKotlin() {
        val composables = sources().flatMap { KotlinTexts.composables(it.readText()) }.toSet()
        val found = sources().flatMap { file ->
            val path = file.path.substringAfter("com/carlink/").substringAfter('/')
            KotlinTexts.visible(file.readText(), screens = (file.path.contains("/app/src/main/") || Regex("/core/(detect|settings|ev)/").containsMatchIn(file.path)) && (english + names).none(path::startsWith), composables)
                .filter { it !in allowed[path].orEmpty() }.map { "$path: \"$it\"" }
        }
        assertEquals("Move these texts to res/values/carlink_*.xml, or allow them here with a reason:\n" + found.joinToString("\n") + "\n",
            emptyList<String>(), found)
    }

    @Test fun theScanFindsWhatADriverWouldSee() {
        fun scan(code: String) = KotlinTexts.visible(code, screens = true)
        assertEquals(listOf("Connect"), scan("""@Composable fun A() { Text("Connect") }"""))
        assertEquals(listOf("Back"), scan("""Icon(painter, contentDescription = "Back")"""))
        assertEquals(listOf("Try again"), scan("""val label = if (failed) "Try again" else null"""))
        assertEquals(listOf("Model: \${name}"), scan("""lines += "Model: ${'$'}{name}" """))
        assertEquals(listOf("Saved"), scan("""Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show()"""))
        assertEquals(emptyList<String>(), scan("""Log.i(TAG, "session is live"); EventLog.add("Home", "launcher sent it")"""))
        assertEquals(emptyList<String>(), scan("""// Text("Connect now")
            |/* "Try again" */ val key = "auto_connect"; val shape = "d MMM HH:mm" """.trimMargin()))
        assertEquals(emptyList<String>(), scan("""@Preview
            |@Composable private fun CardPreview() { Text("Sara's iPhone") }""".trimMargin()))
    }

    /** CarLink's own buttons and rows, raw strings, and sentences with a slash. */
    @Test fun theScanFindsLessObviousOnes() {
        fun scan(code: String) = KotlinTexts.visible(code, screens = true, KotlinTexts.composables("""
            @Composable fun IonButton(text: String) {}
            @Composable
            internal fun Row2(icon: Int, text: String) {}"""))
        assertEquals(listOf("Connect"), scan("""IonButton("Connect", onClick)"""))
        assertEquals(listOf("Off"), scan("""Row2(icon, if (on) null else "Off")"""))
        assertEquals(listOf("Wi-Fi / hotspot name"), scan("""val hint = "Wi-Fi / hotspot name" """))
        assertEquals(listOf("Try it again"), scan("val hint = \"\"\"Try it again\"\"\""))
        assertEquals(emptyList<String>(), scan("""Intent("Connect"); IonButton(stringResource(R.string.a), key = "row-1"); val u = "https://a.b/c d" """))
    }

    private fun sources(): List<File> = listOf("app/src/main/java", "carlink-core/src/main/java")
        .flatMap { File(root, it).walkTopDown().filter { f -> f.extension == "kt" && "Preview" !in f.name } }
        .also { assertTrue("no sources under $root", it.size > 100) }
}

/** Just enough of a Kotlin reader to find text literals and what they are used for. */
internal object KotlinTexts {
    /** Calls and arguments whose text is on screen (or read aloud). */
    private val sink = Regex("""(\bText\(\s*|\btext\s*=\s*|\btitle\s*=\s*|\bcontentDescription\s*=\s*|\bstateDescription\s*=\s*|""" +
        """makeText\([^,()]*,\s*|setContentTitle\(\s*|setContentText\(\s*|setTitle\(\s*|setMessage\(\s*|setText\(\s*)$""")

    /** Statements whose texts only developers read. */
    private val developer = Regex("""(\bLog\.[iwedv]\(|EventLog\.add\(|\bnote\(|\blog\(|\blogLine\(|\berror\(|\brequire\(|\brequireNotNull\(|\bcheck\(|\bcheckNotNull\(|Exception\(|""" +
        """\bRegex\(|SimpleDateFormat\(|\bThread\(|@Suppress\(|@Deprecated\(|\bemit\(|println\(|\.exec\(|\bmark\(|EnginePhase\.)""")

    /** Two words in a row, or a capitalised word that ends a sentence or a label. */
    private val sentence = Regex("""\p{L}{2,}[,:]? +(\p{L}{2,}|\$)|^\p{Lu}\p{Ll}+: """)
    private val hasWord = Regex("""\p{L}{2,}""")
    private val template = Regex("""\$\{[^}]*}|\$\w+""")

    /** The names of the composables [code] declares; a text given to one is on screen. */
    fun composables(code: String): List<String> =
        Regex("""@Composable\b[^\n]*?(?:\n\s*@[^\n]*)*?\s+(?:(?:internal|private|public|inline)\s+)*fun (?:<[^>]*> )?(?:\w+\.)?([A-Z]\w*)\(""").findAll(code).map { it.groupValues[1] }.toList()

    /** The call [at] is an argument of, or null. */
    private fun callAround(code: String, at: Int): String? {
        var depth = 0
        var i = at - 1
        while (i >= 0 && at - i < 1200) {
            when (code[i]) {
                ')', ']', '}' -> depth++
                '[', '{' -> if (depth-- == 0) return null
                '(' -> if (depth-- == 0) {
                    val name = Regex("""\w+$""").find(code.substring((i - 60).coerceAtLeast(0), i).trimEnd())?.value
                    if (name != "if" && name != null) return name
                    depth = 0
                }
            }
            i--
        }
        return null
    }

    fun visible(code: String, screens: Boolean, composables: Collection<String> = emptySet()): List<String> {
        val found = mutableListOf<String>()
        val skipped = previewRanges(code)
        for (literal in literals(code)) {
            if (skipped.any { literal.start in it }) continue
            val before = code.substring((literal.start - 160).coerceAtLeast(0), literal.start)
            val statement = statementBefore(code, literal.start)
            if (developer.containsMatchIn(statement)) continue
            if (Regex("""^\w+:\$.*""").matches(literal.text)) continue // "package:…", a URI
            // "setup-step": a test tag or an animation's name.
            if (Regex("""^[a-z]+(-[a-z]+)*$""").matches(literal.text) && !Regex("""(Text\(|text = )$""").containsMatchIn(before)) continue
            val isSink = sink.containsMatchIn(before) ||
                literal.text.firstOrNull()?.isUpperCase() == true && callAround(code, literal.start) in composables
            val words = literal.text.replace(template, " \\\$ ")
            if (isSink && hasWord.containsMatchIn(literal.text.replace(template, ""))) found += literal.text
            else if (screens && sentence.containsMatchIn(words) && "://" !in words && "MMM" !in words) found += literal.text
        }
        return found
    }

    private class Literal(val start: Int, val text: String)

    /** The text from the last statement start (a line that begins less indented call or a `;`) up to [at]. */
    private fun statementBefore(code: String, at: Int): String {
        var depth = 0
        var i = at - 1
        while (i >= 0 && at - i < 1200) {
            when (code[i]) {
                ')', ']' -> depth++
                '(', '[' -> if (depth > 0) depth--
                ';', '{', '}' -> if (depth == 0) return code.substring(i, at)
                '\n' -> if (depth == 0 && Regex("""^\s*(val|var|return|if|when|fun|Log|EventLog|note|\w+\.\w+\()""").containsMatchIn(code.substring(i + 1, at))) return code.substring(i, at)
            }
            i--
        }
        return code.substring(i + 1, at)
    }

    /** Previews' example data: functions and values with Preview or preview in their name. */
    private fun previewRanges(code: String): List<IntRange> =
        Regex("""(?m)^(@Preview.*\n(@.*\n)*)?.*\b(fun|val|object) [\w.<> ]*[Pp]review\w*""").findAll(code).map { m ->
            val end = Regex("\n(\\)|}|$|\n)").find(code, m.range.last)?.range?.last ?: code.length
            m.range.first..end
        }.toList()

    private fun literals(code: String): List<Literal> {
        val out = mutableListOf<Literal>()
        var i = 0
        while (i < code.length) {
            when {
                code.startsWith("//", i) -> i = code.indexOf('\n', i).let { if (it < 0) code.length else it }
                code.startsWith("/*", i) -> i = code.indexOf("*/", i + 2).let { if (it < 0) code.length else it + 2 }
                code.startsWith("'\"'", i) || code.startsWith("'\\", i) -> i = code.indexOf('\'', i + 2) + 1
                code.startsWith("\"\"\"", i) -> {
                    val end = code.indexOf("\"\"\"", i + 3).let { if (it < 0) code.length else it }
                    out += Literal(i, code.substring(i + 3, end))
                    i = end + 3
                }
                code[i] == '"' -> {
                    val start = i++
                    var braces = 0
                    while (i < code.length && (code[i] != '"' || braces > 0)) {
                        if (code[i] == '\\') i++
                        else if (code.startsWith("\${", i)) { braces++; i++ }
                        else if (braces > 0 && code[i] == '{') braces++
                        else if (braces > 0 && code[i] == '}') braces--
                        i++
                    }
                    out += Literal(start, code.substring(start + 1, i.coerceAtMost(code.length)))
                    i++
                }
                else -> i++
            }
        }
        return out
    }
}
