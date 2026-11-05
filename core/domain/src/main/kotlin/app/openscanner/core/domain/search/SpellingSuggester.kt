// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

/**
 * Did-you-mean for a search that found nothing (A9-D05): "invoise" is offered as "invoice".
 *
 * Each word the index has never seen, and that is long enough to be a typo rather than a short code, is replaced by the
 * closest word the index does know, when one is within [MAX_DISTANCE] edits. A word the index knows is kept as typed, so a
 * suggestion only ever changes what looks misspelled. The index's words come from [wordsBetween], which the search provider
 * reads from the index's vocabulary; a word of the query is looked up only among words of its own length, plus or minus
 * [MAX_DISTANCE], so the lookup never scans more than it needs.
 */
internal object SpellingSuggester {
    /** Shorter words are codes, initials or numbers, and a single edit changes what they mean. */
    const val MIN_LENGTH = 5

    /** Two edits: "invoise" to "invoice" is one, "recepit" to "receipt" is two. */
    const val MAX_DISTANCE = 2

    /**
     * The query with each unknown, close-enough word replaced, or null when no word of it changes. [wordsBetween] returns the
     * index's words whose length is between the two bounds, both inclusive.
     */
    suspend fun suggest(query: String, wordsBetween: suspend (minLength: Int, maxLength: Int) -> List<String>): String? {
        var changed = false
        val corrected = FtsQuery.termsOf(query).map { term ->
            val word = term.lowercase()
            // A term with a digit, a hyphen or an apostrophe is a code or a compound ("e-mail", "2026-11"), and the index holds its
            // parts as separate words: "e-mail" is not a misspelling of "mail", so only a plain word is ever corrected (A9b-006).
            if (word.length < MIN_LENGTH || !term.all { it.isLetter() }) return@map term
            val known = wordsBetween(word.length - MAX_DISTANCE, word.length + MAX_DISTANCE)
            if (word in known) return@map term
            val closest = known
                .map { candidate -> candidate to distance(word, candidate) }
                .filter { it.second <= MAX_DISTANCE }
                // The nearest word wins; between equally near words the alphabetically first, so the same query always
                // gets the same suggestion.
                .minWithOrNull(compareBy<Pair<String, Int>>({ it.second }, { it.first }))
                ?.first
            if (closest == null) {
                term
            } else {
                changed = true
                closest
            }
        }
        return if (changed) corrected.joinToString(" ") else null
    }

    /**
     * The optimal string alignment distance: insertions, deletions, substitutions and the swap of two adjacent letters, each one
     * edit. Adjacent swaps count as one, which is what a typist's "teh" for "the" is.
     */
    internal fun distance(a: String, b: String): Int {
        val rows = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) rows[i][0] = i
        for (j in 0..b.length) rows[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var best = minOf(rows[i - 1][j] + 1, rows[i][j - 1] + 1, rows[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = minOf(best, rows[i - 2][j - 2] + 1)
                }
                rows[i][j] = best
            }
        }
        return rows[a.length][b.length]
    }
}
