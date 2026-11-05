// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect

/** A word printed on a page, with its box in points from the page's top-left corner. */
data class PageWord(val text: String, val box: PdfRect)

/**
 * Finds the text printed beside a form field (M4 4.1, FR-FRM-005): the label a person reads to know what the field is for. The label is
 * the words on the field's own line to its left, or, when there are none, the line just above it. A field's name is often a code
 * (`Text1`), so the label is what the person sees, and it is the third source of [FieldHint].
 */
object NearbyLabels {
    /** How far to the left of a field a label may be, in points. */
    const val MAX_LEFT_GAP: Float = 140f

    /** How far above a field a label may be, in points. */
    const val MAX_ABOVE_GAP: Float = 26f

    /** Two words are one phrase when the space between them is no wider than this, in points. */
    const val MAX_WORD_GAP: Float = 14f

    /** The longest label kept, in characters. */
    const val MAX_LENGTH: Int = 60

    /**
     * The words of a page, from its characters in reading order (a [app.openscanner.engine.pdf.viewer.PdfPageText] layout): a space, a
     * line break or an underscore ends a word, and a word's box covers its characters. An underscore is the blank a field is written on,
     * not label text, so `Name:______` keeps `Name:` as the label of the blank after it. A character with an empty box does not widen a
     * word.
     */
    fun words(codePoints: IntArray, boxes: FloatArray): List<PageWord> {
        val out = ArrayList<PageWord>()
        val text = StringBuilder()
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE

        fun flush() {
            if (text.isNotEmpty() && right > left) {
                out += PageWord(text.toString(), PdfRect(left, top, right, bottom))
            }
            text.clear()
            left = Float.MAX_VALUE
            top = Float.MAX_VALUE
            right = -Float.MAX_VALUE
            bottom = -Float.MAX_VALUE
        }

        for (index in codePoints.indices) {
            val code = codePoints[index]
            if (code == 32 || code == PdfPageText.NEWLINE || code == UNDERSCORE) {
                flush()
                continue
            }
            val l = boxes[4 * index]
            val t = boxes[4 * index + 1]
            val r = boxes[4 * index + 2]
            val b = boxes[4 * index + 3]
            text.appendCodePoint(code)
            if (r > l) {
                left = minOf(left, l)
                top = minOf(top, t)
                right = maxOf(right, r)
                bottom = maxOf(bottom, b)
            }
        }
        flush()
        return out
    }

    /** The label of [field], or null when no words are near it. */
    fun labelFor(field: PdfRect, words: List<PageWord>): String? {
        if (field.isEmpty) return null
        val left = sameLineLeft(field, words)
        if (left.isNotEmpty()) return phrase(left, keepEnd = true)
        val above = lineAbove(field, words)
        return if (above.isNotEmpty()) phrase(above, keepEnd = false) else null
    }

    /** The words on the field's line to its left, nearest first, up to the first wide gap. */
    private fun sameLineLeft(field: PdfRect, words: List<PageWord>): List<PageWord> {
        val candidates = words.filter { word ->
            val box = word.box
            box.right <= field.left + TOLERANCE &&
                field.left - box.right <= MAX_LEFT_GAP &&
                overlapsVertically(box, field)
        }.sortedByDescending { it.box.right }
        val run = ArrayList<PageWord>()
        var previousLeft = field.left
        for (word in candidates) {
            if (previousLeft - word.box.right > MAX_WORD_GAP && run.isNotEmpty()) break
            run += word
            previousLeft = word.box.left
        }
        return run.reversed()
    }

    /** The words of the nearest line above the field that overlap it horizontally, in reading order. */
    private fun lineAbove(field: PdfRect, words: List<PageWord>): List<PageWord> {
        val above = words.filter { word ->
            val box = word.box
            box.bottom <= field.top + TOLERANCE &&
                field.top - box.bottom <= MAX_ABOVE_GAP &&
                box.right > field.left &&
                box.left < field.right
        }
        val nearest = above.maxByOrNull { it.box.bottom } ?: return emptyList()
        val line = above.filter { kotlin.math.abs(it.box.bottom - nearest.box.bottom) <= LINE_TOLERANCE }
        return line.sortedBy { it.box.left }
    }

    private fun overlapsVertically(box: PdfRect, field: PdfRect): Boolean {
        val shared = minOf(box.bottom, field.bottom) - maxOf(box.top, field.top)
        val smaller = minOf(box.height, field.height)
        return smaller > 0f && shared > smaller / 2f
    }

    /**
     * The words as one phrase, kept to [MAX_LENGTH]. A label to the left of a field is cut from its start, so the words nearest the field
     * (its end) are kept; a label above is cut from its end, so the start that names the field is kept (A12b-024).
     */
    private fun phrase(words: List<PageWord>, keepEnd: Boolean): String? {
        val text = words.joinToString(" ") { it.text }.trim()
        if (text.isEmpty()) return null
        if (text.length <= MAX_LENGTH) return text
        return if (keepEnd) text.takeLast(MAX_LENGTH).trimStart() else text.take(MAX_LENGTH).trimEnd()
    }

    private const val TOLERANCE: Float = 2f
    private const val LINE_TOLERANCE: Float = 3f
    private const val UNDERSCORE: Int = 95
}
