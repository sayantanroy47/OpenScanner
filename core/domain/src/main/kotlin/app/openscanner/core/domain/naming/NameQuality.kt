// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.naming

import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.trustedLineText
import app.openscanner.core.model.TextTrust
import app.openscanner.core.model.findAllIn
import java.util.Locale

/**
 * Whether text read from a page can name a document (review round 3, A9b-001; the D2 device pass of 2026-10-31).
 *
 * The device pass named new scans "tha Kaa Amaha fuion", "¿snonuquco pasand o ..." and "JOSIADE": OCR output from a photographed
 * page, used as the title. The app has no dictionary, and a spell check would need one, so this is not a dictionary test. Two cheap
 * checks stop the text that is not words:
 *
 * - the recogniser's confidence in every word of three or more letters must reach [MIN_WORD_CONFIDENCE], the same bar a value
 *   needs to apply on its own (`SuggestionPolicy.AUTO_APPLY`), and their mean must reach 0.9 ([TextTrust]). A word the
 *   recogniser was not sure of is not a name;
 * - each word must look like a word of its script: one script only, a case shape people write (`Kaa`, `GMBH`, `McDonald`, not
 *   `tHa`), a vowel in a Latin word, no run of consonants or of vowels that the languages do not write, and no letter three times
 *   in a row.
 *
 * Text that fails is not used at all, not even as a name waiting in the inbox. The name falls back to the next part of the
 * template, and with nothing else left the document keeps the title it has: the date-based or "Scan …" title the app gave it.
 */
object NameQuality {
    /** The recogniser confidence each word of three or more letters needs in a first line that names a document. */
    const val MIN_WORD_CONFIDENCE: Float = TextTrust.WORD_MIN_CONFIDENCE

    /** The fewest letters a word needs to be judged. Shorter words ("a", "of", "Mr") are never judged. */
    private const val MIN_LETTERS = TextTrust.MIN_LETTERS

    /** The longest run of consonants a Latin word may have. English allows five in `strengths`; a longer run is not written. */
    private const val MAX_CONSONANT_RUN = 5

    /** The longest run of vowels a Latin word may have (`queue` has four). */
    private const val MAX_VOWEL_RUN = 4

    /** The longest first line that is kept as a name, as the extractor cuts it. */
    private const val MAX_FIRST_LINE = 80

    /** The vowels of the Latin-script languages the app reads, lower-cased. */
    private const val LATIN_VOWELS = "aeiouyàáâãäåæèéêëìíîïòóôõöøœùúûüýÿ"

    /** Abbreviations that are written without a vowel, lower-cased, and are words all the same. */
    private val ABBREVIATIONS = setOf(
        "mrs", "ltd", "llc", "llp", "plc", "pty", "pvt", "bhd", "inc", "corp", "gmbh", "srl", "sarl", "sas", "spa", "ltda",
    )

    private val NOT_LETTER = Regex("[^\\p{L}]+")
    private val WHITESPACE = Regex("\\s+")
    private val TRIPLE = Regex("(\\p{L})\\1\\1")

    /**
     * The consonants German compounds write three times in a row ("Schifffahrt", "Brennnessel", "Schwimmmeister"). Any other letter
     * three times over is OCR noise ("aaa", "ooo") and not a word.
     */
    private const val TRIPLE_CONSONANTS = "flmnst"
    private val CAMEL_HUMP = Regex("\\p{Ll}\\p{Lu}")
    private val SURNAME = Regex("(Mc|Mac)\\p{Lu}\\p{Ll}+")

    /**
     * The first line of the first page, as the name template may use it, or null when it cannot name a document: a line with a word
     * the recogniser was not sure of, or text that is not words. The line is the one the extractor reads too, so the name and the
     * title the person sees agree.
     */
    fun firstLineOf(pages: List<ExtractionPage>): String? {
        val first = pages.minByOrNull { it.pageIndex }?.text?.lines?.firstOrNull() ?: return null
        // The same sureness bars as the extractor's first line and the library's subtitle (TextTrust, A3-004): every judged word at
        // [MIN_WORD_CONFIDENCE] or more, and their mean at 0.9 or more.
        val line = trustedLineText(first)?.take(MAX_FIRST_LINE) ?: return null
        return line.takeIf { NamingTemplate.isUsableFirstLine(it) }
    }

    /**
     * True when every word of [line] of three or more letters looks like a word. A line with no such word passes here: a value with
     * no long word (an initial company suffix such as `BP AG`) is not judged on its words.
     */
    fun isWordyLine(line: String): Boolean =
        line.split(WHITESPACE).filter { it.count(Char::isLetter) >= MIN_LETTERS }.all { isWordLike(it) }

    /** True when [word] looks like a word: each part of it (split at marks such as an apostrophe or hyphen) passes [isWordPiece]. */
    fun isWordLike(word: String): Boolean =
        NOT_LETTER.split(word).filter { it.length >= MIN_LETTERS }.all { isWordPiece(it) }

    private fun isWordPiece(piece: String): Boolean {
        val lower = piece.lowercase(Locale.ROOT)
        if (lower in ABBREVIATIONS) return true
        // A word is in one script. A Latin letter beside a Cyrillic or Greek lookalike is a misread, not a word.
        val scripts = piece.mapTo(HashSet()) { Character.UnicodeScript.of(it.code) }
        if (scripts.size != 1) return false
        if (scripts.single() != Character.UnicodeScript.LATIN) return true
        if (!hasWordCase(piece)) return false
        if (lower.none { it in LATIN_VOWELS }) return false
        if (longestRun(lower) { it in LATIN_VOWELS } > MAX_VOWEL_RUN) return false
        if (longestRun(lower) { it !in LATIN_VOWELS } > MAX_CONSONANT_RUN) return false
        return TRIPLE.findAllIn(lower).all { it.groupValues[1] in TRIPLE_CONSONANTS }
    }

    /** All capitals, all small, or a capital then small letters, with `Mc` and `Mac` surnames allowed their capital after the prefix. */
    private fun hasWordCase(piece: String): Boolean {
        if (piece.all { it.isUpperCase() } || piece.all { it.isLowerCase() }) return true
        if (piece.first().isUpperCase() && piece.drop(1).all { it.isLowerCase() }) return true
        return CAMEL_HUMP.containsMatchIn(piece) && SURNAME.matches(piece)
    }

    private fun longestRun(text: String, inRun: (Char) -> Boolean): Int {
        var best = 0
        var current = 0
        for (c in text) {
            current = if (inRun(c)) current + 1 else 0
            if (current > best) best = current
        }
        return best
    }
}
