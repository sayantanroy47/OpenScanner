// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import java.text.Normalizer
import java.util.Locale

/**
 * One thing Find can offer beside documents: a tool, or a settings section (Milestone R, N2).
 *
 * @param title the name the person reads, as the tool or section names itself.
 * @param subtitle the line under the name, when the item has one.
 * @param words other words the item answers to, so a plain word finds it ("compress" finds Make a PDF smaller).
 * @param value what opening the item does; the matcher never looks at it.
 * @param advanced true for a tool that lives inside another tool (Expert compression under Make smaller). It is offered after the
 *   everyday tools, so the one a person reaches for first is first (R.6 fix).
 */
data class FindCandidate<T>(
    val title: String,
    val subtitle: String?,
    val words: List<String>,
    val value: T,
    val advanced: Boolean = false,
)

/**
 * Find's action matches (Milestone R, N2): typing a plain word offers the tools and settings it names.
 *
 * A candidate matches when every word typed starts a word of its title, subtitle or answers-to words. Those that match the title
 * come first, then the rest by name. An advanced tool comes after every everyday one, whatever its match, so "compress" offers Make
 * a PDF smaller before Expert compression, which lives inside it (R.6 fix). Pure, so the rule is tested on the host without a screen
 * or a registry.
 */
object FindMatcher {
    /** Marks are part of a word, so a Devanagari vowel sign does not split it (A9d). */
    private val separator = Regex("[^\\p{L}\\p{N}\\p{M}]+")

    /**
     * The combining accents, which decomposition splits off a letter; they are dropped so "resume" finds "Résumé" (A9c-DEF04). Only
     * the Latin, Greek and Cyrillic accents: a vowel sign of another script is a letter of its word (A9d).
     */
    private val accent = Regex("[\\u0300-\\u036F]+")

    /** The words in [text]: lower case, no accents, letters and digits only, in order, each once. */
    fun tokens(text: String): List<String> = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(accent, "")
        .split(separator)
        .filter { it.isNotEmpty() }
        .distinct()

    /** The candidates [query] finds, best first and at most [limit] of them. Empty for a query with no words in it. */
    fun <T> match(query: String, candidates: List<FindCandidate<T>>, limit: Int = DEFAULT_LIMIT): List<FindCandidate<T>> {
        val terms = tokens(query)
        if (terms.isEmpty() || limit <= 0) return emptyList()
        return candidates
            .mapNotNull { candidate -> rank(terms, candidate)?.let { rank -> candidate to rank } }
            .sortedWith(
                compareBy<Pair<FindCandidate<T>, Int>> { it.first.advanced }
                    .thenBy { it.second }
                    .thenBy { it.first.title.lowercase(Locale.ROOT) },
            )
            .take(limit)
            .map { it.first }
    }

    /** 0 when every word starts a word of the title, 1 when some match elsewhere, null when one word finds nothing. */
    private fun <T> rank(terms: List<String>, candidate: FindCandidate<T>): Int? {
        val title = tokens(candidate.title)
        val elsewhere = tokens(listOfNotNull(candidate.subtitle).plus(candidate.words).joinToString(" "))
        if (terms.any { term -> (title + elsewhere).none { it.startsWith(term) } }) return null
        return if (terms.all { term -> title.any { it.startsWith(term) } }) TITLE_MATCH else ELSEWHERE_MATCH
    }

    /** How many candidates a query may offer. */
    const val DEFAULT_LIMIT: Int = 6

    private const val TITLE_MATCH: Int = 0
    private const val ELSEWHERE_MATCH: Int = 1
}
