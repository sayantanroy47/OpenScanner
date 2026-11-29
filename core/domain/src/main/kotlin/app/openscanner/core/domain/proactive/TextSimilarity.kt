// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.model.findAllIn
import java.util.Locale

/**
 * How alike two texts are, by the words they share (M6 6.3, FR-AI-016, FR-AI-015).
 *
 * A text is its set of words of three or more letters or digits, in lower case. Two texts are compared by the share of words
 * they have in common (Jaccard): a scan of the same letter read twice shares nearly all its words, two different letters from
 * the same company share the letterhead and little else. Word order is not used, so a page read in another order still matches.
 */
object TextSimilarity {
    private val WORD = Regex("""[\p{L}\p{N}]{3,}""")

    /** The words of [text], lower case, as a set. */
    fun tokens(text: String): Set<String> =
        WORD.findAllIn(text.lowercase(Locale.ROOT)).mapTo(HashSet()) { it.value }

    /** The share of words two sets have in common, from 0 to 1. Empty texts are not alike to anything. */
    fun jaccard(a: Set<String>, b: Set<String>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val shared = a.count { it in b }
        val union = a.size + b.size - shared
        return shared.toFloat() / union
    }

    /**
     * The [count] words of [text] that say most about it: the most frequent words of five letters or more that are not common
     * English, German, French or Spanish filler. Ties go to the alphabetically first, so the same text always gives the same words.
     */
    fun distinctive(text: String, count: Int): List<String> {
        val frequency = WORD.findAllIn(text.lowercase(Locale.ROOT))
            .map { it.value }
            .filter { it.length >= MIN_DISTINCTIVE_LENGTH && it.all { c -> c.isLetter() } && it !in FILLER }
            .groupingBy { it }
            .eachCount()
        return frequency.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(count)
            .map { it.key }
    }

    private const val MIN_DISTINCTIVE_LENGTH = 5

    private val FILLER: Set<String> = setOf(
        "about", "above", "after", "again", "their", "there", "these", "those", "which", "while", "where", "would",
        "should", "could", "other", "every", "under", "until", "between", "through", "during", "before", "being",
        "page", "pages", "total", "amount", "date", "number", "details", "please", "thank", "thanks", "dear",
        "https", "email", "phone", "mobile", "street", "office", "account", "customer",
        "seite", "dieser", "diese", "dieses", "eines", "einer", "damit", "wenn", "sind", "ihre", "ihrer", "bitte",
        "votre", "vous", "avec", "pour", "dans", "cette", "leurs", "sont", "merci",
        "para", "como", "pero", "usted", "entre", "desde", "gracias", "todos", "todas",
    )
}
