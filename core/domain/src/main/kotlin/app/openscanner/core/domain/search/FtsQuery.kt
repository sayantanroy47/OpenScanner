// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.model.findAllIn

/**
 * A user's query turned into an FTS MATCH expression (FR-SRCH-001).
 *
 * This is the security- and correctness-sensitive part of search, and it is a separate file because of
 * it. An FTS MATCH expression is a small language: `"` starts a phrase, `*` is a prefix wildcard, `-`
 * negates, `OR` and `NOT` are operators, `:` and `^` are column filters, and `(` and `)` group. A user's
 * text pasted into it raw is a syntax error at best - `SQLITE_ERROR: malformed MATCH expression` on
 * every keystroke - and a *different query* at worst, which is the kind of bug that quietly returns the
 * wrong results.
 *
 * The policy is therefore: the user's words are data, never syntax. Each term is quoted, and the only
 * syntax this builder emits is the one it decides on - a prefix wildcard on the last term, which is what
 * makes search-as-you-type work.
 */
object FtsQuery {
    /**
     * Builds the MATCH expression for [input], or null when there is nothing searchable in it.
     *
     * The result is a conjunction of quoted terms with the last one prefix-matched:
     *
     * ```
     * "invoice" "total" "12"*
     * ```
     *
     * A conjunction rather than a disjunction because a search box that widens as you type is
     * confusing: "invoice total" should narrow to pages with both, and a user who wants either can
     * search twice.
     */
    fun of(input: String): String? {
        val terms = termsOf(input)
        if (terms.isEmpty()) return null
        return terms.mapIndexed { index, term ->
            val quoted = quote(term)
            // Only the final term is prefix-matched, so "invo" finds "invoice" while a completed earlier
            // term does not also match every word that starts with it.
            if (index == terms.lastIndex && shouldPrefixMatch(term)) "$quoted*" else quoted
        }.joinToString(" ")
    }

    /**
     * The expression for the trigram index: every term of three or more characters, quoted, all required.
     *
     * No wildcard: a trigram match is already a substring match, so "1234" finds "5551234" and "日本語" finds any page
     * that contains it. Terms shorter than a trigram cannot be looked up and are left out; null when none is long enough,
     * which is the case the short-query scan serves.
     */
    fun substringOf(input: String): String? {
        val terms = substringTerms(input)
        if (terms.isEmpty()) return null
        return terms.joinToString(" ") { quote(it) }
    }

    /** The terms [substringOf] looks up: those long enough for a trigram, in the order typed. */
    fun substringTerms(input: String): List<String> =
        termsOf(input).filter { it.codePointCount(0, it.length) >= TRIGRAM_LENGTH }

    /**
     * The query as the terms it is read as, joined by single spaces: the punctuation [termsOf] takes off the edges is gone, so
     * "CV." is "CV". The short-query scan matches its text literally, so it must be given this and not the raw input, or a
     * query typed with a full stop or a comma finds nothing.
     */
    fun normalised(input: String): String = termsOf(input).joinToString(" ")

    /** True when a query has only terms too short for the trigram index. */
    fun isShort(input: String): Boolean =
        termsOf(input).let { terms ->
            terms.isNotEmpty() &&
                terms.none { it.codePointCount(0, it.length) >= TRIGRAM_LENGTH }
        }

    /**
     * The terms of a query.
     *
     * Split on whitespace after trimming the punctuation that would otherwise become its own term: a
     * user typing "total:" means the word "total", not a column filter, and "£1,234.56" is one value
     * rather than three.
     */
    fun termsOf(input: String): List<String> = TOKEN.findAllIn(input.trim())
        .mapNotNull { match ->
            val phrase = match.groups[1]
            if (phrase != null) phraseTerm(phrase.value) else wordTerm(match.value)
        }
        .toList()

    /**
     * A run in quotation marks is one term, the phrase its words make, so "table tennis" is found as those two words side by side.
     * A quote opens only at the start of a word, and closes at a quote that ends one; a run never closed runs to the end of the query, so a
     * phrase still being typed is searched as typed. Quotes that enclose nothing are dropped.
     */
    private fun phraseTerm(content: String): String? =
        content.split(WHITESPACE).mapNotNull { wordTerm(it) }.joinToString(" ").takeIf { it.isNotEmpty() }

    /** One word of a query, with its edge punctuation taken off; null when nothing searchable is left. */
    private fun wordTerm(token: String): String? =
        token.trim { character -> character in EDGE_PUNCTUATION }
            // A term of only punctuation has nothing to match, and quoting it would make FTS look for a
            // phrase that cannot exist.
            .takeIf { term -> term.isNotBlank() && term.any { it.isLetterOrDigit() } }

    /**
     * True when a term is worth prefix-matching.
     *
     * Short terms are not: "a*" matches most of the library, and a search that returns everything is
     * slower and less useful than one that returns nothing. Numeric terms are not either, because a
     * partial number is almost never what the user means - someone typing "1234" wants "1234", not
     * "12345" and "123456".
     */
    private fun shouldPrefixMatch(term: String): Boolean =
        term.length >= MIN_PREFIX_LENGTH && term.any { it.isLetter() } && term.none { it.isDigit() } &&
            // A phrase is matched exactly, so "table tennis" is not widened to "table tennis…" by its last word.
            term.none { it == ' ' }

    /**
     * Wraps a term in double quotes, escaping the ones inside it.
     *
     * FTS's phrase syntax escapes a literal quote by doubling it, which is the same convention SQL uses
     * and the reason this is a function rather than an interpolation.
     */
    private fun quote(term: String): String = "\"" + term.replace("\"", "\"\"") + "\""

    /** True when a query has anything to search for, without building the expression. */
    fun isSearchable(input: String): Boolean = termsOf(input).isNotEmpty()

    private val WHITESPACE = Regex("\\s+")

    /**
     * One token of a query: a run in quotation marks (group 1, without the marks) that starts a word and ends at a quote that is followed by
     * a space or the end, or runs to the end when it is never closed; otherwise a word of non-space characters.
     */
    private val TOKEN = Regex("""(?:^|(?<=\s))["“”„]([^"“”„]*)(?:["“”„](?=\s|\z)|\z)|\S+""")

    /**
     * The punctuation dropped from a term's edges.
     *
     * Sentence punctuation and currency symbols, which a user types as part of a sentence rather than as
     * part of a word. Interior punctuation is kept, because "1,234.56" and "e-mail" both mean exactly
     * what they look like.
     */
    private val EDGE_PUNCTUATION = setOf(
        '.', ',', ';', ':', '!', '?', '"', '\'', '(', ')', '[', ']', '{', '}', '<', '>',
        '£', '$', '€', '¥', '#', '@', '~', '`', '|', '\\', '/',
    )

    /** Below this a prefix wildcard matches too much to be useful. */
    const val MIN_PREFIX_LENGTH = 3

    /** The trigram tokenizer indexes runs of three characters, so a shorter term cannot be looked up in it. */
    const val TRIGRAM_LENGTH = 3
}
