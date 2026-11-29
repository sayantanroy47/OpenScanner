// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.learn

import app.openscanner.core.model.findAllIn
import java.util.Locale

/**
 * The words a document is compared on, for the personal classifier (M6 6.1-03).
 *
 * Words are lower-cased runs of at least three letters, so a date's day and month and a bare amount do not become features that
 * every document shares. Common words of the languages the app reads are dropped, because they carry no information about the
 * kind of document. The issuer, when one was read, is one more token of its own (`issuer:<key>`), because an issuer repeated across
 * documents is the strongest signal a folder choice has.
 *
 * Chinese, Japanese and Korean do not put spaces between words, so a run of their characters is one long word that another document
 * never shares. Each such run of three characters or more also yields its overlapping two-character pieces (A9b-D03), so documents
 * on the same subject share tokens. The run itself is kept too.
 */
object Tokenizer {
    /** The most tokens one document contributes. A long document does not outweigh the rest of the library. */
    const val MAX_TOKENS: Int = 600

    private val WORD = Regex("""\p{L}[\p{L}\p{Nd}]{2,}""")

    private val CJK_RUN = Regex("""[\p{IsHan}\p{IsHiragana}\p{IsKatakana}\p{IsHangul}]+""")

    /** The shortest run of CJK characters that is read as pairs. A run of two is one pair, so a two-character word is a token too. */
    private const val CJK_WORD_MIN = 2

    private val STOP_WORDS: Set<String> = setOf(
        "the", "and", "for", "with", "from", "this", "that", "are", "was", "not", "you", "your", "all", "per", "page",
        "und", "der", "die", "das", "den", "mit", "von", "sie", "ist", "nicht", "auf", "ein", "eine",
        "les", "des", "une", "est", "pour", "dans", "avec", "par", "que", "qui",
    )

    /** The tokens of [text], in reading order, with stop words and runs with no letter left out. */
    fun tokens(text: String): List<String> {
        val lower = text.lowercase(Locale.ROOT)
        val words = WORD.findAllIn(lower).map { it.range.first to it.value }
        val pairs = CJK_RUN.findAllIn(lower)
            .filter { it.value.length >= CJK_WORD_MIN }
            .flatMap { run -> (0 until run.value.length - 1).map { at -> (run.range.first + at) to run.value.substring(at, at + 2) } }
        // Read in the order the text has them, so a long document keeps its first words when the limit cuts it.
        return (words + pairs).sortedBy { it.first }
            .map { it.second }
            .filter { token -> token !in STOP_WORDS && token.any(Char::isLetter) }
            .take(MAX_TOKENS)
            .toList()
    }

    /** The token that stands for a correspondent or issuer, given its normalised key. Spaces become underscores so a token stays one token. */
    fun issuerToken(matchKey: String): String = "issuer:" + matchKey.replace(' ', '_')
}
