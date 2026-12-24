package com.carlink.app.i18n

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** One text resource. [items] is empty name → text for a string, quantity → text for plurals. */
internal data class TextResource(val name: String, val file: String, val plural: Boolean, val translatable: Boolean, val items: Map<String, String>)

/** What a translation must keep of the English texts; docs/TRANSLATING.md explains each rule. */
internal object TranslationRules {
    fun read(folder: File): List<TextResource> = folder.listFiles { f -> f.name.startsWith("carlink_") && f.extension == "xml" }.orEmpty().sorted().flatMap { file ->
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
        (0 until root.childNodes.length).mapNotNull { root.childNodes.item(it) as? Element }.mapNotNull { e ->
            val items = when (e.tagName) {
                "string" -> mapOf("" to e.textContent)
                "plurals" -> e.getElementsByTagName("item").let { list ->
                    (0 until list.length).map { list.item(it) as Element }.associate { it.getAttribute("quantity") to it.textContent }
                }
                else -> return@mapNotNull null
            }
            TextResource(e.getAttribute("name"), file.name, e.tagName == "plurals", e.getAttribute("translatable") != "false", items)
        }
    }

    private val placeholder = Regex("""%(?:(\d+)\$)?[-#+0,(]*\d*(?:\.\d+)?([a-zA-Z%])""") // no space flag: "50 % or more" holds no value

    /** "%1$s %d" → [1s, 1d]: which value goes where, whatever the order. */
    fun placeholders(text: String): List<String> {
        var next = 0
        return placeholder.findAll(text).filter { it.groupValues[2] != "%" }
            .map { (it.groupValues[1].ifEmpty { (++next).toString() }) + it.groupValues[2].lowercase() }.distinct().sorted().toList()
    }

    /**
     * What Android's formatting makes of [text], or null when it is fine. "%1$d % fini" and "%1$d % der" compile and
     * then crash or print rubbish: a lone % needs %%. A text without values is shown as it is, so its % is plain.
     */
    fun formatProblem(text: String): String? {
        if (placeholders(text).isEmpty() && "%%" !in text) return null
        val rest = numbered.replace(text.replace("%%", ""), "")
        if ('%' in rest) return "write %% for a percent sign, and values as %1\$s"
        val values = numbered.findAll(text.replace("%%", "")).associate { it.groupValues[1].toInt() to it.groupValues[2] }
        val samples = Array<Any>(values.keys.maxOrNull() ?: 0) { i -> when (values[i + 1]) { "d" -> 7; "f" -> 1.5; else -> "x" } }
        return runCatching { String.format(java.util.Locale.ROOT, text, *samples) }.exceptionOrNull()?.let { "can't be filled in: $it" }
    }
    private val numbered = Regex("""%(\d+)\$[-#+0,(]*\d*(?:\.\d+)?([sdf])""")

    /** aapt drops an apostrophe that has no backslash, without a warning. */
    private fun bareApostrophe(text: String) = !(text.startsWith('"') && text.endsWith('"')) && Regex("""(?<!\\)'""").containsMatchIn(text)

    /** [quantities]: the plural forms the language uses for whole numbers. An absent text is fine: it shows in English. */
    fun problems(english: List<TextResource>, translated: List<TextResource>, quantities: Set<String>): List<String> {
        val source = english.associateBy { it.name }
        val problems = mutableListOf<String>()
        translated.groupBy { it.name }.filterValues { it.size > 1 }.keys.forEach { problems += "$it: twice" }
        for (t in translated) {
            fun problem(text: String) { problems += "${t.file} ${t.name}: $text" }
            val e = source[t.name]
            when {
                e == null -> { problem("not an English text (renamed or removed?)"); continue }
                !e.translatable -> { problem("must stay as it is (translatable=\"false\"); leave it out"); continue }
                e.plural != t.plural -> { problem(if (e.plural) "must be <plurals>" else "must be <string>"); continue }
                e.file != t.file -> problem("belongs in ${e.file}")
            }
            val expected = placeholders(e!!.items["other"] ?: e.items.values.first())
            if (t.plural) {
                (quantities + "other" - t.items.keys).sorted().forEach { problem("quantity \"$it\" is missing") }
                (t.items.keys - quantities - "other" - "many").forEach { problem("this language has no quantity \"$it\"") }
            }
            for ((quantity, text) in t.items) {
                val got = placeholders(text)
                val where = if (quantity.isEmpty()) "" else " ($quantity)"
                // "one" may say it without the number ("a phone").
                val fits = if (quantity == "one" || quantity == "zero" || quantity == "two") expected.containsAll(got) else got == expected
                if (!fits) problem("has values $got, English has $expected$where")
                // Only where English has values: elsewhere the text isn't formatted.
                if (expected.isNotEmpty()) formatProblem(text)?.let { problem("$it$where") }
                if (text.isBlank()) problem("empty$where")
                if (bareApostrophe(text)) problem("write \\' for an apostrophe$where")
            }
        }
        return problems
    }
}
