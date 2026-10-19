// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr

import java.text.Normalizer

/**
 * Comparing text the way the search index does: without case and without accents (M1 1.10-06).
 *
 * The index folds both ("Résumé" and "resume" are one word), so anything that has to agree with it about *what matched* -
 * the highlight on the page a result opens, the title badge on a row - folds the same way.
 */
object TextFold {
    private val MARKS = Regex("\\p{Mn}+")

    fun of(text: String): String = MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase()
}

/**
 * Which words on a page a search query matched (M1 1.10-06).
 *
 * The search found the page by its text; this finds *where* on it, from the words the recogniser boxed. A word matches
 * when it contains a query term once both are folded - containing rather than equal, because the substring index finds
 * "1234" inside "5551234" and the page should show it there too. A term the index would have stemmed ("invoices") is
 * also tried without a trailing "s", the one inflection that is common to every language the packs cover.
 */
object OcrHighlights {
    fun matching(result: OcrPageResult, terms: List<String>): List<OcrSelection.WordRef> {
        val folded = terms.map(TextFold::of).filter { it.isNotEmpty() }.flatMap { term ->
            if (term.length > MIN_STEM && term.endsWith("s")) listOf(term, term.dropLast(1)) else listOf(term)
        }
        if (folded.isEmpty()) return emptyList()
        return buildList {
            result.lines.forEachIndexed { lineIndex, line ->
                line.words.forEachIndexed { wordIndex, word ->
                    val text = TextFold.of(word.text)
                    if (word.hasUsableBox && folded.any { it in text }) add(OcrSelection.WordRef(lineIndex, wordIndex))
                }
            }
        }
    }

    private const val MIN_STEM = 3
}
