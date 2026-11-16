// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import java.text.Normalizer
import java.util.Locale

/**
 * The key a name is sorted by, stored beside the name (A14b-006, schema 29).
 *
 * SQLite's `COLLATE NOCASE` folds A to Z only, so "Éclair" sorted after "Zebra" and "Ärzte" after "Zoll". The bundled SQLite has no
 * ICU, so the order is made in Kotlin, once per write, and stored: the library can then page through a sorted list in SQL.
 *
 * The key is accent- and case-blind, like a collator at primary strength: the name is decomposed (NFKD, which also turns full-width
 * letters, ligatures and circled numbers into plain ones), the accents of the Latin, Greek and Cyrillic alphabets and the vowel points
 * of Hebrew and Arabic are dropped, letters with no decomposition are spelled out (ß as ss, æ as ae, ø as o, ł as l), and the rest is
 * lower-cased without regard to the phone's language. Runs of digits sort by their value, so "Scan 2" comes before "Scan 10".
 *
 * Why not `java.text.Collator`: its keys are ICU's, and they change between Android releases. A key stored by one release and compared
 * with a key made by the next would put rows out of order with nothing to repair them. Unicode decomposition is stable by Unicode's
 * own policy, so a key stored today still sorts beside one made after an update. Marks of other scripts (Devanagari, Thai) are kept:
 * there they are letters, not accents.
 */
object NameSortKey {
    /** The longest key kept. A name is rarely past 100 characters; a key only needs to order, not to hold the name. */
    const val MAX_LENGTH: Int = 160

    /**
     * The character before a run of digits, giving the run's length: shorter numbers sort first, so 2 comes before 10. It is below the
     * space, and control characters are dropped from names, so it can never be confused with a character of the name.
     */
    private const val NUMBER_MARK: Int = 0x01

    /** The longest run length the mark can say; longer runs (an account number) compare digit by digit among themselves. */
    private const val MAX_RUN_LENGTH: Int = 0x1E

    /** The sort key of [name]. Empty for a name with nothing to sort by. */
    fun of(name: String): String {
        val text = Normalizer.normalize(name, Normalizer.Form.NFKD)
        val out = StringBuilder(minOf(text.length, MAX_LENGTH))
        var pendingSpace = false
        var index = 0
        while (index < text.length && out.length < MAX_LENGTH) {
            val codePoint = text.codePointAt(index)
            if (Character.isDigit(codePoint)) {
                val digits = StringBuilder()
                var end = index
                while (end < text.length) {
                    val next = text.codePointAt(end)
                    if (!Character.isDigit(next)) break
                    digits.append('0' + Character.digit(next, DECIMAL))
                    end += Character.charCount(next)
                }
                if (pendingSpace) out.append(' ')
                pendingSpace = false
                val value = digits.trimStart('0').ifEmpty { "0" }
                out.append((NUMBER_MARK + minOf(value.length, MAX_RUN_LENGTH)).toChar()).append(value)
                index = end
            } else {
                when {
                    // Й is a letter of the Cyrillic alphabet, not И with an accent: it is put back together, and sorts between И and К.
                    codePoint == COMBINING_BREVE && out.isNotEmpty() && out[out.length - 1] == CYRILLIC_I -> {
                        out.setCharAt(out.length - 1, CYRILLIC_SHORT_I)
                    }

                    isIgnorable(codePoint) -> {
                        Unit
                    }

                    Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) -> {
                        pendingSpace = out.isNotEmpty()
                    }

                    else -> {
                        if (pendingSpace) out.append(' ')
                        pendingSpace = false
                        out.append(fold(codePoint))
                    }
                }
                index += Character.charCount(codePoint)
            }
        }
        return if (out.length > MAX_LENGTH) out.substring(0, MAX_LENGTH) else out.toString()
    }

    /**
     * Whether [a] and [b] are the same name to a person: equal after trimming, composing (NFC) and lower-casing. Accents count
     * ("año" is not "ano"), case does not ("Tax" is "tax"). Two names that are the same always have the same [of], so a lookup by key
     * finds every candidate, and this decides among them.
     */
    fun sameName(a: String, b: String): Boolean = folded(a) == folded(b)

    private fun folded(name: String): String = Normalizer.normalize(name.trim(), Normalizer.Form.NFC).lowercase(Locale.ROOT)

    /** Accents and points that a person does not sort by, and characters that are not seen at all. */
    private fun isIgnorable(codePoint: Int): Boolean =
        codePoint in COMBINING_DIACRITICS ||
            codePoint in COMBINING_EXTENDED ||
            codePoint in COMBINING_SUPPLEMENT ||
            codePoint in COMBINING_FOR_SYMBOLS ||
            codePoint in COMBINING_HALF_MARKS ||
            codePoint in HEBREW_POINTS ||
            codePoint in ARABIC_MARKS ||
            codePoint == ARABIC_SUPERSCRIPT_ALEF ||
            codePoint == KANA_VOICED_MARK ||
            codePoint == KANA_SEMI_VOICED_MARK ||
            Character.isISOControl(codePoint) ||
            Character.getType(codePoint) == Character.FORMAT.toInt()

    /** [codePoint] lower-cased, with the letters that have no decomposition spelled out. */
    private fun fold(codePoint: Int): String {
        val lower = Character.toLowerCase(codePoint)
        return SPELLED[lower] ?: String(Character.toChars(lower))
    }

    private const val DECIMAL = 10
    private const val COMBINING_BREVE = 0x0306
    private const val CYRILLIC_I = 'и'
    private const val CYRILLIC_SHORT_I = 'й'
    private val COMBINING_DIACRITICS = 0x0300..0x036F
    private val COMBINING_EXTENDED = 0x1AB0..0x1AFF
    private val COMBINING_SUPPLEMENT = 0x1DC0..0x1DFF
    private val COMBINING_FOR_SYMBOLS = 0x20D0..0x20FF
    private val COMBINING_HALF_MARKS = 0xFE20..0xFE2F
    private val HEBREW_POINTS = 0x0591..0x05C7
    private val ARABIC_MARKS = 0x064B..0x065F
    private const val ARABIC_SUPERSCRIPT_ALEF = 0x0670
    private const val KANA_VOICED_MARK = 0x3099
    private const val KANA_SEMI_VOICED_MARK = 0x309A

    /** Letters with no Unicode decomposition, by their lower-case form, and how they are spelled for sorting. */
    private val SPELLED: Map<Int, String> = mapOf(
        'ß'.code to "ss",
        'æ'.code to "ae",
        'œ'.code to "oe",
        'ø'.code to "o",
        'đ'.code to "d",
        'ð'.code to "d",
        'ł'.code to "l",
        'þ'.code to "th",
        'ı'.code to "i",
        'ħ'.code to "h",
        'ŧ'.code to "t",
        'ŋ'.code to "n",
        // Greek final sigma is the same letter as sigma.
        'ς'.code to "σ",
    )
}
