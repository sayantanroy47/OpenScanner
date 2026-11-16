// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer.reflow

import app.openscanner.engine.pdf.viewer.PdfPageText
import kotlin.math.max

/**
 * Reflow (FR-VWR-009): a page's text as paragraphs and headings in reading order, for reading on a narrow screen.
 *
 * There is no layout model yet (phase 5.2), so the order comes from MuPDF's own lines and a heuristic: lines are grouped into
 * paragraphs by the space between them and their indent, a line that is taller than the body and short is a heading, and a
 * page with two columns of narrow lines separated by a gutter is read down the left column, then down the right, with lines
 * that span the gutter (headings, full-width figures' captions) kept in place between the two.
 *
 * Each character of a block's text keeps the index of the page character it came from, so read aloud can highlight the word
 * on the page. Joins the reflow inserts (a space between lines, or nothing where a hyphen was broken) carry [NO_SOURCE].
 */
object PdfReflow {
    /** Where a block's text came from in its page. */
    const val NO_SOURCE: Int = -1

    /** A line narrower than this share of the page is a column line: a body line in a two-column page, not a heading. */
    private const val NARROW_SHARE = 0.55f

    /** A gutter is a gap of at least this share of the page's text width (and at least [MIN_GUTTER_PT]). */
    private const val GUTTER_SHARE = 0.04f
    private const val MIN_GUTTER_PT = 12f

    /** Lines needed on each side of a gutter before the page is read as two columns. */
    private const val MIN_COLUMN_LINES = 3

    /** A paragraph ends at a gap this many line heights tall. */
    private const val PARAGRAPH_GAP = 0.6f

    /** A line this many times the body height, and short, is a heading. */
    private const val HEADING_HEIGHT = 1.25f
    private const val HEADING_LEVEL_ONE = 1.6f
    private const val HEADING_MAX_CHARS = 140

    /** A first line indented by this many line heights, after a short line, starts a paragraph. */
    private const val INDENT = 0.8f

    /** Reflows one page. An empty page gives no blocks. */
    fun build(page: Int, text: PdfPageText): List<ReflowBlock> {
        val lines = lines(text)
        if (lines.isEmpty()) return emptyList()
        val body = medianHeight(lines)
        val pageRight = lines.maxOf { it.right }
        val pageLeft = lines.minOf { it.left }
        val gutter = gutterOf(lines, pageLeft, pageRight)
        val ordered = readingOrder(lines, gutter)
        return paragraphs(page, ordered, body, pageRight)
    }

    /** One line of the page's text: its characters with their sources, and the box they cover. */
    internal class Line(
        val text: String,
        val sources: IntArray,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val height: Float get() = bottom - top
        val width: Float get() = right - left
    }

    /** The lines of a page: text is split at line breaks, runs of spaces collapse, and boxes are the union of their characters. */
    internal fun lines(text: PdfPageText): List<Line> {
        val out = ArrayList<Line>()
        val chars = StringBuilder()
        val sources = ArrayList<Int>()
        var boxed = false
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE

        fun flush() {
            // Trailing spaces go; a line that is only spaces is not a line.
            var end = chars.length
            while (end > 0 && chars[end - 1].isWhitespace()) end--
            if (end > 0 && boxed) {
                out += Line(
                    text = chars.substring(0, end),
                    sources = sources.subList(0, end).toIntArray(),
                    left = left,
                    top = top,
                    right = right,
                    bottom = bottom,
                )
            }
            chars.setLength(0)
            sources.clear()
            boxed = false
            left = Float.MAX_VALUE
            top = Float.MAX_VALUE
            right = -Float.MAX_VALUE
            bottom = -Float.MAX_VALUE
        }

        for (index in 0 until text.size) {
            val code = text.codePoints[index]
            if (code == PdfPageText.NEWLINE) {
                flush()
                continue
            }
            val box = text.box(index)
            val space = Character.isWhitespace(code) || Character.isSpaceChar(code)
            // A run of spaces collapses to one, and no line starts with a space.
            if (space && (chars.isEmpty() || chars[chars.length - 1] == ' ')) continue
            val before = chars.length
            if (space) {
                chars.append(' ')
                sources += index
            } else {
                chars.appendCodePoint(code)
                repeat(chars.length - before) { sources += index }
            }
            if (!box.isEmpty) {
                boxed = true
                left = minOf(left, box.left)
                top = minOf(top, box.top)
                right = maxOf(right, box.right)
                bottom = maxOf(bottom, box.bottom)
            }
        }
        flush()
        return out
    }

    private fun medianHeight(lines: List<Line>): Float {
        val heights = lines.map { it.height }.sorted()
        return heights[heights.size / 2].coerceAtLeast(1f)
    }

    /**
     * The x position of the gutter between two columns, or null when the page is one column. Only narrow lines count: a
     * line spanning most of the page is a heading or a full-width paragraph, and it would hide the gap.
     */
    internal fun gutterOf(lines: List<Line>, pageLeft: Float, pageRight: Float): Float? {
        val textWidth = pageRight - pageLeft
        if (textWidth <= 0f) return null
        val narrow = lines.filter { it.width < textWidth * NARROW_SHARE }.sortedBy { it.left }
        if (narrow.size < MIN_COLUMN_LINES * 2) return null
        val threshold = max(MIN_GUTTER_PT, textWidth * GUTTER_SHARE)
        var reach = narrow[0].right
        var best: Float? = null
        var bestWidth = 0f
        for (k in 1 until narrow.size) {
            val line = narrow[k]
            val gap = line.left - reach
            if (gap > threshold && gap > bestWidth) {
                val centre = (reach + line.left) / 2f
                val leftCount = narrow.count { it.right <= centre }
                val rightCount = narrow.count { it.left >= centre }
                if (leftCount >= MIN_COLUMN_LINES && rightCount >= MIN_COLUMN_LINES) {
                    best = centre
                    bestWidth = gap
                }
            }
            reach = max(reach, line.right)
        }
        return best
    }

    /**
     * The lines in reading order. Without a gutter, down the page. With one, the column lines between two spanning lines are
     * read left column first, then right, and the spanning line follows them.
     */
    internal fun readingOrder(lines: List<Line>, gutter: Float?): List<Line> {
        val byTop = lines.sortedWith(compareBy({ it.top }, { it.left }))
        if (gutter == null) return byTop
        val out = ArrayList<Line>(lines.size)
        val left = ArrayList<Line>()
        val right = ArrayList<Line>()
        fun flushColumns() {
            out += left.sortedBy { it.top }
            out += right.sortedBy { it.top }
            left.clear()
            right.clear()
        }
        for (line in byTop) {
            when {
                line.right <= gutter -> {
                    left += line
                }

                line.left >= gutter -> {
                    right += line
                }

                else -> {
                    flushColumns()
                    out += line
                }
            }
        }
        flushColumns()
        return out
    }

    private fun paragraphs(page: Int, ordered: List<Line>, body: Float, pageRight: Float): List<ReflowBlock> {
        val blocks = ArrayList<ReflowBlock>()
        val current = Accumulator()
        var previous: Line? = null
        for (line in ordered) {
            val prev = previous
            val heading = line.height >= body * HEADING_HEIGHT && line.text.length <= HEADING_MAX_CHARS
            val startsNew = prev == null ||
                heading || (prev.height >= body * HEADING_HEIGHT && prev.text.length <= HEADING_MAX_CHARS) ||
                line.top - prev.bottom > body * PARAGRAPH_GAP ||
                (line.left > prev.left + body * INDENT && prev.right < pageRight - body)
            if (startsNew) {
                current.flush(page, blocks)
            }
            current.append(line, heading, body)
            previous = line
        }
        current.flush(page, blocks)
        return blocks
    }

    /** Builds one block: joins lines, mending a hyphen broken at a line end. */
    private class Accumulator {
        private val text = StringBuilder()
        private val sources = ArrayList<Int>()
        private var heading = false
        private var level = 0

        /** A heading is always one line, because the caller starts a block at every heading and after one. */
        fun append(line: Line, isHeading: Boolean, body: Float) {
            if (text.isEmpty()) {
                heading = isHeading
                level = when {
                    !isHeading -> 0
                    line.height >= body * HEADING_LEVEL_ONE -> 1
                    else -> 2
                }
            }
            if (text.isNotEmpty()) {
                val last = text[text.length - 1]
                val first = line.text.firstOrNull()
                if (last == '-' && text.length > 1 && text[text.length - 2].isLetter() && first != null && first.isLowerCase()) {
                    // A word broken at the line end: the hyphen goes, and the two halves join.
                    text.setLength(text.length - 1)
                    sources.removeAt(sources.size - 1)
                } else {
                    text.append(' ')
                    sources += NO_SOURCE
                }
            }
            text.append(line.text)
            sources.addAll(line.sources.toList())
        }

        fun flush(page: Int, into: MutableList<ReflowBlock>) {
            if (text.isNotEmpty()) {
                val kind = if (heading) ReflowKind.HEADING else ReflowKind.BODY
                into += ReflowBlock(
                    page = page,
                    kind = kind,
                    level = if (heading) level else 0,
                    text = text.toString(),
                    sources = sources.toIntArray(),
                )
            }
            text.setLength(0)
            sources.clear()
            heading = false
            level = 0
        }
    }
}

/** What a block is: body text, or a heading the outline shows. */
enum class ReflowKind { BODY, HEADING }

/**
 * A paragraph or a heading of reflow text. [sources] has one entry per UTF-16 unit of [text]: the index of the page character it
 * came from, or [PdfReflow.NO_SOURCE]. [level] is 1 or 2 for a heading and 0 for body text.
 */
class ReflowBlock(
    val page: Int,
    val kind: ReflowKind,
    val level: Int,
    val text: String,
    val sources: IntArray,
) {
    init {
        require(sources.size == text.length) { "A block has one source per character" }
    }
}

/** The outline of a reflow document: each heading, with the index of its block. */
data class ReflowHeading(val block: Int, val level: Int, val title: String)

/** Headings of a reflow document, in order, for the outline. */
fun List<ReflowBlock>.headings(): List<ReflowHeading> = mapIndexedNotNull { index, block ->
    if (block.kind == ReflowKind.HEADING) ReflowHeading(index, block.level, block.text) else null
}
