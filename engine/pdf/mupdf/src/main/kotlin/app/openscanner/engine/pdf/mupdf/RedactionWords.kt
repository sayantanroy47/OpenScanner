// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

/**
 * The words a redaction box touches, and so the glyphs it must take out besides those under it (DT5-A5-02).
 *
 * MuPDF's redaction tests each glyph alone, with the glyph's box shrunk by a tenth on every side: a word the box covered in part kept
 * its other letters ("Roo" of "Rooster"), and a glyph the box only grazed stayed whole. A redaction must never remove less than the
 * person covered, so every word with at least one character whose box meets the redaction box goes whole, and the words beside it on
 * the same line, which the box does not touch, stay.
 *
 * A word is a run of characters on one line between spaces. A Chinese or Japanese character is a word of its own: those scripts put no
 * space between words, and a line of them would otherwise go whole.
 */
internal object RedactionWords {
    /** The floats per character in the native list: code, left, top, right, bottom. */
    const val FIELDS = 5

    /** The code of the row that ends a line. */
    const val LINE_END = -1

    /**
     * The middle of every character of every word that [chars] (rows of [FIELDS] floats, in page space) has touching the box
     * ([left], [top]) to ([right], [bottom]), as x, y pairs. Empty when the box touches no character.
     */
    fun points(chars: FloatArray, left: Float, top: Float, right: Float, bottom: Float): FloatArray {
        val out = ArrayList<Float>()
        touchedWords(chars, left, top, right, bottom) { start, end ->
            for (row in start until end) {
                val at = row * FIELDS
                out += (minOf(chars[at + 1], chars[at + 3]) + maxOf(chars[at + 1], chars[at + 3])) / 2f
                out += (minOf(chars[at + 2], chars[at + 4]) + maxOf(chars[at + 2], chars[at + 4])) / 2f
            }
        }
        return out.toFloatArray()
    }

    /**
     * The box of every touched word that reaches outside the redaction box, as left, top, right, bottom in page space (DT6-A5a).
     * On a scanned page the word is in the picture too: the picture is cleared over these, so a word the box covers half of is not
     * left readable beside or above the box. A word wholly inside the box adds nothing and is left out.
     */
    fun regions(chars: FloatArray, left: Float, top: Float, right: Float, bottom: Float): FloatArray {
        val x0 = minOf(left, right)
        val x1 = maxOf(left, right)
        val y0 = minOf(top, bottom)
        val y1 = maxOf(top, bottom)
        val out = ArrayList<Float>()
        touchedWords(chars, left, top, right, bottom) { start, end ->
            var wordLeft = Float.POSITIVE_INFINITY
            var wordTop = Float.POSITIVE_INFINITY
            var wordRight = Float.NEGATIVE_INFINITY
            var wordBottom = Float.NEGATIVE_INFINITY
            for (row in start until end) {
                val at = row * FIELDS
                wordLeft = minOf(wordLeft, chars[at + 1], chars[at + 3])
                wordRight = maxOf(wordRight, chars[at + 1], chars[at + 3])
                wordTop = minOf(wordTop, chars[at + 2], chars[at + 4])
                wordBottom = maxOf(wordBottom, chars[at + 2], chars[at + 4])
            }
            val inside = wordLeft >= x0 && wordRight <= x1 && wordTop >= y0 && wordBottom <= y1
            if (!inside && wordRight > wordLeft && wordBottom > wordTop) {
                out += wordLeft
                out += wordTop
                out += wordRight
                out += wordBottom
            }
        }
        return out.toFloatArray()
    }

    /** Calls [each] with the first row and the row after the last of every word that has a character touching the box. */
    private inline fun touchedWords(
        chars: FloatArray,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        each: (start: Int, end: Int) -> Unit,
    ) {
        val x0 = minOf(left, right)
        val x1 = maxOf(left, right)
        val y0 = minOf(top, bottom)
        val y1 = maxOf(top, bottom)
        val rows = chars.size / FIELDS
        var start = 0
        while (start < rows) {
            val code = codeAt(chars, start)
            if (code == LINE_END || isSeparator(code)) {
                start++
                continue
            }
            var end = start + 1
            if (!standsAlone(code)) {
                while (end < rows) {
                    val next = codeAt(chars, end)
                    if (next == LINE_END || isSeparator(next) || standsAlone(next)) break
                    end++
                }
            }
            if ((start until end).any { touches(chars, it, x0, y0, x1, y1) }) each(start, end)
            start = end
        }
    }

    /** Whether the box of the character in [row] meets the box: an edge on an edge counts, as a touch of the glyph. */
    private fun touches(chars: FloatArray, row: Int, x0: Float, y0: Float, x1: Float, y1: Float): Boolean {
        val at = row * FIELDS
        val left = minOf(chars[at + 1], chars[at + 3])
        val right = maxOf(chars[at + 1], chars[at + 3])
        val top = minOf(chars[at + 2], chars[at + 4])
        val bottom = maxOf(chars[at + 2], chars[at + 4])
        return left <= x1 && right >= x0 && top <= y1 && bottom >= y0
    }

    private fun codeAt(chars: FloatArray, row: Int): Int = chars[row * FIELDS].toInt()

    /** A space of any kind, or a zero-width space: what ends a word. */
    internal fun isSeparator(code: Int): Boolean =
        code !in 0..Character.MAX_CODE_POINT || Character.isWhitespace(code) || Character.isSpaceChar(code) || code == ZERO_WIDTH_SPACE

    /** A character that is a word by itself: the Han, Hiragana and Katakana scripts write words without spaces between them. */
    internal fun standsAlone(code: Int): Boolean {
        if (code !in 0..Character.MAX_CODE_POINT) return false
        return when (Character.UnicodeScript.of(code)) {
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> true
            else -> false
        }
    }

    private const val ZERO_WIDTH_SPACE = 0x200B
}
