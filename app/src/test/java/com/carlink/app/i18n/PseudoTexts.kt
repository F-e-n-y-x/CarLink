package com.carlink.app.i18n

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources

/**
 * CarLink's texts as a long language would have them: about 30 % longer, with accents, still readable
 * ("Coonnéct yoour phoone"). For tests only. Android's own texts and the values filled in stay as they are.
 */
@Suppress("DEPRECATION")
internal class PseudoResources(base: Resources) : Resources(base.assets, base.displayMetrics, base.configuration) {
    override fun getText(id: Int): CharSequence = super.getText(id).let { if (own(id)) lengthen(it.toString()) else it }
    override fun getQuantityText(id: Int, quantity: Int): CharSequence =
        super.getQuantityText(id, quantity).let { if (own(id)) lengthen(it.toString()) else it }

    private fun own(id: Int) = id ushr 24 == 0x7f

    companion object {
        private val value = Regex("""%(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?[a-zA-Z%]""")
        private val accents = mapOf('a' to 'à', 'e' to 'é', 'i' to 'î', 'o' to 'ô', 'u' to 'ù', 'A' to 'À', 'E' to 'É')

        fun lengthen(text: String): String = buildString {
            var letters = 0
            var i = 0
            while (i < text.length) {
                val format = value.matchAt(text, i)
                if (format != null) { append(format.value); i = format.range.last + 1; continue }
                val c = text[i++]
                append(c)
                // Every third letter twice, the second one with its accent.
                if (c.isLetter() && ++letters % 3 == 0) append(accents[c] ?: c.lowercaseChar())
            }
        }
    }
}

internal class PseudoContext(base: Context) : ContextWrapper(base) {
    private val pseudo by lazy { PseudoResources(base.resources) }
    override fun getResources(): Resources = pseudo
    override fun getApplicationContext(): Context = this
}
