// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer

/**
 * A stretch of characters on one page: [start] and [end] are indices into the page's [PdfPageText], both inclusive.
 */
data class PdfTextRange(val start: Int, val end: Int) {
    init {
        require(start >= 0 && start <= end) { "A text range runs forwards from $start to $end" }
    }

    val size: Int get() = end - start + 1
}

/**
 * Text selection on one PDF page (M3 3.2, FR-VWR-005): what a long press picks, how the handles snap, what the selection says and
 * where to draw it. Pure functions over [PdfPageText], so the rules are tested on the host, not through the screen.
 *
 * Words are runs of characters with no whitespace between them; a line ends at [PdfPageText.NEWLINE]. A handle that is dragged
 * onto a word takes the word's start (for the start handle) or its end (for the end handle), so a selection never splits a word.
 */
object PdfTextSelection {
    /** How much a vertical miss weighs against a horizontal one when a point is matched to a character. */
    private const val LINE_WEIGHT = 4f

    /** True for the characters that separate words: whitespace, no-break spaces and the line end. */
    fun isSeparator(code: Int): Boolean =
        code == PdfPageText.NEWLINE || Character.isWhitespace(code) || Character.isSpaceChar(code)

    /** The word the character at [index] belongs to, or null when that character is a separator or the index is off the page. */
    fun wordAt(text: PdfPageText, index: Int): PdfTextRange? {
        if (index !in 0 until text.size || isSeparator(text.codePoints[index])) return null
        var start = index
        while (start > 0 && !isSeparator(text.codePoints[start - 1])) start--
        var end = index
        while (end < text.size - 1 && !isSeparator(text.codePoints[end + 1])) end++
        return PdfTextRange(start, end)
    }

    /**
     * The start of a selection that begins at [index]: the start of its word, or the next word's first character when [index] is
     * on a separator. Null when nothing follows.
     */
    fun snapStart(text: PdfPageText, index: Int): Int? {
        if (index !in 0 until text.size) return null
        wordAt(text, index)?.let { return it.start }
        return (index until text.size).firstOrNull { !isSeparator(text.codePoints[it]) }
    }

    /**
     * The end of a selection that finishes at [index]: the end of its word, or the previous word's last character when [index] is
     * on a separator. Null when nothing precedes.
     */
    fun snapEnd(text: PdfPageText, index: Int): Int? {
        if (index !in 0 until text.size) return null
        wordAt(text, index)?.let { return it.end }
        return (index downTo 0).firstOrNull { !isSeparator(text.codePoints[it]) }
    }

    /** The line the character at [index] is on, without its line end, or null when the index is off the page or the line is blank. */
    fun lineAt(text: PdfPageText, index: Int): PdfTextRange? {
        if (index !in 0 until text.size || text.codePoints[index] == PdfPageText.NEWLINE) return null
        var start = index
        while (start > 0 && text.codePoints[start - 1] != PdfPageText.NEWLINE) start--
        var end = index
        while (end < text.size - 1 && text.codePoints[end + 1] != PdfPageText.NEWLINE) end++
        val blank = (start..end).all { isSeparator(text.codePoints[it]) }
        return if (blank) null else PdfTextRange(start, end)
    }

    /** The character nearest the point ([x], [y]) in points, preferring the line it is on. Null when the page has no characters. */
    fun nearest(text: PdfPageText, x: Float, y: Float): Int? {
        var best: Int? = null
        var bestCost = Float.MAX_VALUE
        for (index in 0 until text.size) {
            if (text.codePoints[index] == PdfPageText.NEWLINE) continue
            val box = text.box(index)
            if (box.isEmpty) continue
            val dx = when {
                x < box.left -> box.left - x
                x > box.right -> x - box.right
                else -> 0f
            }
            val dy = when {
                y < box.top -> box.top - y
                y > box.bottom -> y - box.bottom
                else -> 0f
            }
            val cost = dy * LINE_WEIGHT + dx
            if (cost < bestCost) {
                bestCost = cost
                best = index
            }
        }
        return best
    }

    /** The text of [range], with a line break where the page has one. */
    fun textOf(text: PdfPageText, range: PdfTextRange): String {
        val builder = StringBuilder()
        for (index in range.start..minOf(range.end, text.size - 1)) {
            builder.appendCodePoint(text.codePoints[index])
        }
        return builder.toString().trimEnd()
    }

    /**
     * The rectangles that cover [range], one per line, in points. Each line's characters are joined into one rectangle, so the
     * highlight is a band per line rather than a box per letter.
     */
    fun rectsOf(text: PdfPageText, range: PdfTextRange): List<PdfRect> {
        val rects = ArrayList<PdfRect>()
        var current: PdfRect? = null
        for (index in range.start..minOf(range.end, text.size - 1)) {
            if (text.codePoints[index] == PdfPageText.NEWLINE) {
                current?.let { rects += it }
                current = null
                continue
            }
            val box = text.box(index)
            if (box.isEmpty) continue
            val centre = (box.top + box.bottom) / 2f
            val open = current
            current = if (open == null || centre < open.top || centre > open.bottom) {
                open?.let { rects += it }
                box
            } else {
                PdfRect(
                    left = minOf(open.left, box.left),
                    top = minOf(open.top, box.top),
                    right = maxOf(open.right, box.right),
                    bottom = maxOf(open.bottom, box.bottom),
                )
            }
        }
        current?.let { rects += it }
        return rects
    }

    /** A range from two indices, whichever order they came in. */
    fun between(a: Int, b: Int): PdfTextRange = PdfTextRange(minOf(a, b), maxOf(a, b))
}
