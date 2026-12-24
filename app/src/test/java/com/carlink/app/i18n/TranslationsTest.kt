package com.carlink.app.i18n

import android.icu.text.PluralRules
import com.carlink.app.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/** Every translation keeps what the code needs of the English texts (docs/TRANSLATING.md). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class TranslationsTest {
    @get:Rule val folder = TemporaryFolder()

    private val root = File(System.getProperty("carlink.repoRoot") ?: "..")
    private val resources = listOf("app/src/main/res", "carlink-core/src/main/res").map { File(root, it) }

    private fun quantities(tag: String): Set<String> =
        PluralRules.forLocale(Locale.forLanguageTag(tag)).let { rules -> (0..1000).map { rules.select(it.toDouble()) }.toSet() }

    private fun translations(res: File) = res.listFiles().orEmpty().filter { it.name.startsWith("values-") && TranslationRules.read(it).isNotEmpty() }
    private fun tag(folder: File) = folder.name.removePrefix("values-").let { q -> if (q.startsWith("b+")) q.drop(2).replace('+', '-') else q.replace("-r", "-") }

    @Test fun everyTranslationFitsTheEnglishTexts() {
        val problems = resources.flatMap { res ->
            val english = TranslationRules.read(File(res, "values"))
            assertTrue(english.isNotEmpty())
            translations(res).flatMap { dir -> TranslationRules.problems(english, TranslationRules.read(dir), quantities(tag(dir))).map { "${dir.name}/$it" } }
        }
        assertEquals(problems.joinToString("\n"), emptyList<String>(), problems)
    }

    /** Each compiles, keeps its value, and crashes or prints rubbish on screen. */
    @Test fun aLonePercentSignIsFound() {
        for (bad in listOf("Bereit: %1\$d %", "%1\$d % der Fälle", "%1\$d % fini", "%1\$d% s", "%1\$d %s")) {
            assertTrue(bad, TranslationRules.formatProblem(bad) != null)
        }
        for (good in listOf("Bereit: %1\$d %%", "%2\$s : %1\$d", "%1\$.1f s", "100 %", "Ohne Wert")) {
            assertEquals(good, null, TranslationRules.formatProblem(good))
        }
    }

    @Test fun theEnglishTextsCanBeFilledIn() {
        val problems = resources.flatMap { TranslationRules.read(File(it, "values")) }
            .flatMap { t -> t.items.values.mapNotNull { text -> TranslationRules.formatProblem(numbered(text))?.let { "${t.name}: $it" } } }
        assertEquals(problems.joinToString("\n"), emptyList<String>(), problems)
    }

    /** English may leave a single value without its number. */
    private fun numbered(text: String) = Regex("""%([sd])""").replace(text.replace("%%", "\u0000")) { "%1\$${it.groupValues[1]}" }.replace("\u0000", "%%")

    @Test fun theLanguagesAreTheTranslationFolders() {
        assertEquals(listOf("en") + resources.flatMap(::translations).map(::tag).distinct().sorted(), BuildConfig.LANGUAGES.split(","))
    }

    /** Values whose order a translation may have to change, and plurals Android can choose from. */
    @Test fun theEnglishTextsCanBeTranslated() {
        val problems = resources.flatMap { TranslationRules.read(File(it, "values")) }.flatMap { text ->
            text.items.values.mapNotNull { t ->
                val open = Regex("""%[-#+ 0,(]*\d*(\.\d+)?[sdf]""").findAll(t).count()
                "${text.name}: number the values (%1\$s, %2\$s)".takeIf { open > 1 }
            } + listOfNotNull("${text.name}: no \"other\"".takeIf { text.plural && "other" !in text.items })
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test fun mistakesAreFound() {
        val english = write("values", """
            <string name="carlink_a">Connect %1${'$'}s to %2${'$'}s</string>
            <string name="carlink_b" translatable="false">CarPlay</string>
            <string name="carlink_c">Back</string>
            <plurals name="carlink_n"><item quantity="one">%1${'$'}d phone</item><item quantity="other">%1${'$'}d phones</item></plurals>""")
        fun check(tag: String, texts: String) = TranslationRules.problems(TranslationRules.read(english), TranslationRules.read(write("values-x", texts)), quantities(tag))
            .map { it.substringAfter("carlink_strings.xml ") }

        assertEquals(emptyList<String>(), check("fr", """<string name="carlink_a">Relier %2${'$'}s et %1${'$'}s</string>
            <plurals name="carlink_n"><item quantity="one">Un téléphone</item><item quantity="other">%1${'$'}d téléphones</item></plurals>"""))
        assertEquals(listOf("carlink_a: has values [1s], English has [1s, 2s]", "carlink_b: must stay as it is (translatable=\"false\"); leave it out",
            "carlink_c: write \\' for an apostrophe", "carlink_d: not an English text (renamed or removed?)"),
            check("fr", """<string name="carlink_a">Relier %1${'$'}s</string><string name="carlink_b">CarPlay</string>
                <string name="carlink_c">L'arrière</string><string name="carlink_d">Rien</string>"""))
        assertEquals(listOf("carlink_n: quantity \"few\" is missing", "carlink_n: quantity \"many\" is missing"),
            check("pl", """<plurals name="carlink_n"><item quantity="one">%1${'$'}d telefon</item><item quantity="other">%1${'$'}d telefonu</item></plurals>"""))
        assertEquals(listOf("carlink_n: must be <plurals>"), check("fr", """<string name="carlink_n">%1${'$'}d téléphones</string>"""))
    }

    private fun write(name: String, texts: String): File = File(folder.root, name).apply { mkdirs() }.also {
        File(it, "carlink_strings.xml").writeText("<resources>$texts</resources>")
    }
}
