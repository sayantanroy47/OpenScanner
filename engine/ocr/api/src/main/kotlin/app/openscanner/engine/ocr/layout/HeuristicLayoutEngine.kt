// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.layout

import app.openscanner.engine.ocr.ReadingOrder
import kotlin.math.abs
import kotlin.math.ceil

/**
 * A geometric layout analyser: it reads a page's structure from line boxes, segments, emphasis and picture boxes, with no
 * model (M3 5.2).
 *
 * The order of work is the one a reader would follow:
 *
 * 1. **Running headers and footers** are found first, because they would otherwise sit in the middle of every reading.
 *    A line in the top or bottom band whose text (digits ignored) repeats on half the pages, or that is a bare page number,
 *    is a header or footer. A single page has no repetition to go on, so only page numbers qualify there.
 * 2. **Figures** are the boxes of the page's pictures. A line whose centre lies on a picture is that picture's text, not
 *    body text, and the picture becomes a [BlockKind.FIGURE] placed in the reading order by its top edge.
 * 3. **Reading order** of the body is the recursive XY-cut of [ReadingOrder]: two columns are read down one and then the
 *    other, a full-width heading is read before the columns under it.
 * 4. **Blocks** are cut out of each XY-cut region: a table is a run of rows whose cells line up in columns, a list item starts
 *    at a bullet or a number, a heading is a short line set larger than the body, or set in bold where the body is not, and a
 *    paragraph ends at a gap taller than [PARAGRAPH_GAP] of a body line.
 * 5. **Columns** are the left edges the body's blocks share: two or more blocks starting at the same place, away from the
 *    others, make a column.
 *
 * All sizes are measured against the body's median line height, so the same rules serve a 9-point letter and a poster, and
 * every box is a page fraction, as [LayoutLine] requires.
 */
object HeuristicLayoutEngine : LayoutEngine {
    override fun analyze(pages: List<LayoutPage>): DocumentLayout {
        val roles = marginRoles(pages)
        return DocumentLayout(
            pages.mapIndexed { index, page -> analyzePage(index, page, roles[index]) },
        )
    }

    /** A line's gap to the line before it, in body line heights, above which a new paragraph begins. */
    const val PARAGRAPH_GAP = 0.6f

    /** A line this many times the body's line height, or taller, is set large enough to be a heading. */
    const val HEADING_HEIGHT = 1.2f

    /** A heading may run to this many characters. Anything longer is a sentence that happens to be large or bold. */
    const val MAX_HEADING_CHARS = 120

    /** Rows whose cells line up, in a row of at least this many, make a table. */
    const val MIN_TABLE_ROWS = 3

    /** Cell edges closer than this fraction of the page width count as aligned. */
    const val ALIGN_TOLERANCE = 0.01f

    /** Left edges closer than this fraction of the page width belong to one column. */
    const val COLUMN_TOLERANCE = 0.05f

    /** A column must hold at least this many blocks; a single indented paragraph is not a column. */
    const val MIN_BLOCKS_PER_COLUMN = 2

    /** The top and bottom bands, as page fractions, in which a repeated line is a running header or footer. */
    const val MARGIN_BAND = 0.08f

    private const val MIN_HEIGHT = 1e-4f

    /** The gutter threshold the layout's fraction boxes were tuned with (A3b-001); see [bodyBlocks]. */
    private const val LEGACY_FRACTION_GUTTER = 1.5f
    private const val MAX_LEVEL = 4

    /** A block narrower than this share of the body's span can sit in a column; wider blocks are full width. */
    private const val NARROW_SHARE = 0.6f

    /** A bold heading that is not large is set at the smallest heading level. */
    private const val BOLD_HEADING_LEVEL = 3

    private val LIST_MARKER =
        Regex("""^\s*([•●◦▪■‣⁃\-–—*]|\(?\d{1,3}[.)]|\(?[a-zA-Z][.)])\s+""")
    private val BARE_PAGE_NUMBER =
        Regex("""^\s*(page\s+)?[-–—\[(]*\s*\d{1,5}\s*([-–—\])]|(of|/)\s*\d{1,5})?\s*$""", RegexOption.IGNORE_CASE)
    private val DIGITS = Regex("""\d+""")
    private val SPACES = Regex("""\s+""")

    /** The body's size and weight, against which a line is judged a heading. */
    private class Body(val size: Float, val mostlyBold: Boolean) {
        fun isLarge(line: LayoutLine): Boolean = line.height >= HEADING_HEIGHT * size

        /** Set in bold where the body is not: a bold lead-in is emphasis only when the rest of the page is regular. */
        fun isEmphasised(line: LayoutLine): Boolean = line.bold && !mostlyBold

        /** A line a heading may be made of: large, or emphasised. */
        fun isHeadingLike(line: LayoutLine): Boolean = isLarge(line) || isEmphasised(line)
    }

    // ------------------------------------------------------------------ margins

    /** For each page, the margin lines (by index) that are running headers or footers, and which. */
    private fun marginRoles(pages: List<LayoutPage>): List<Map<Int, BlockKind>> {
        // A repeated line needs at least two pages to repeat on, and half the document's pages once there are many.
        val threshold = if (pages.size < 2) Int.MAX_VALUE else maxOf(2, ceil(pages.size * 0.5).toInt())
        val pagesSeen = HashMap<Pair<BlockKind, String>, MutableSet<Int>>()
        pages.forEachIndexed { pageIndex, page ->
            page.lines.forEach { line ->
                val role = marginRole(line) ?: return@forEach
                pagesSeen.getOrPut(role to normalise(line.text)) { mutableSetOf() }.add(pageIndex)
            }
        }
        return pages.mapIndexed { pageIndex, page ->
            page.lines.withIndex().mapNotNull { (lineIndex, line) ->
                val role = marginRole(line) ?: return@mapNotNull null
                val repeated = (pagesSeen[role to normalise(line.text)]?.size ?: 0) >= threshold
                if (repeated || BARE_PAGE_NUMBER.matches(line.text)) lineIndex to role else null
            }.toMap()
        }
    }

    private fun marginRole(line: LayoutLine): BlockKind? = when {
        line.top < MARGIN_BAND -> BlockKind.HEADER
        line.bottom > 1f - MARGIN_BAND -> BlockKind.FOOTER
        else -> null
    }

    /** The text with its digits replaced, so "Page 3" and "Page 4" are the same running header. */
    private fun normalise(text: String): String =
        text.lowercase().replace(DIGITS, "#").replace(SPACES, " ").trim()

    // ------------------------------------------------------------------ a page

    private fun analyzePage(pageIndex: Int, page: LayoutPage, roles: Map<Int, BlockKind>): PageLayout {
        val headers = roles.filterValues { it == BlockKind.HEADER }.keys.sorted()
            .map { LayoutBlock(BlockKind.HEADER, listOf(page.lines[it])) }
        val footers = roles.filterValues { it == BlockKind.FOOTER }.keys.sorted()
            .map { LayoutBlock(BlockKind.FOOTER, listOf(page.lines[it])) }
        val bodyIndices = page.lines.indices.filter { it !in roles }
        val figureOf = HashMap<Int, Int>()
        for (index in bodyIndices) {
            val centreX = (page.lines[index].left + page.lines[index].right) / 2f
            val centreY = (page.lines[index].top + page.lines[index].bottom) / 2f
            val figure = page.figures.indexOfFirst { box ->
                centreX >= box.left && centreX <= box.right && centreY >= box.top && centreY <= box.bottom
            }
            if (figure >= 0) figureOf[index] = figure
        }
        val body = bodyIndices.filter { it !in figureOf }.map { page.lines[it] }
        val bodyBlocks = if (body.isEmpty()) emptyList() else bodyBlocks(body)
        val placedBody = placeColumns(bodyBlocks)
        val figures = page.figures.mapIndexed { figureIndex, box ->
            val lines = figureOf.filterValues { it == figureIndex }.keys.sorted().map { page.lines[it] }
            LayoutBlock(BlockKind.FIGURE, lines.sortedWith(compareBy<LayoutLine>({ it.top }, { it.left })), box = box)
        }.sortedBy { it.box?.top ?: 0f }
        val placed = insertFigures(placedBody.first, figures)
        return PageLayout(pageIndex, headers + placed + footers, placedBody.second)
    }

    /**
     * Places each figure among the body blocks: before the first body block that starts below it, or after the last one.
     * Figures keep their order, and the text of a figure stays with it.
     */
    private fun insertFigures(body: List<LayoutBlock>, figures: List<LayoutBlock>): List<LayoutBlock> {
        if (figures.isEmpty()) return body
        val out = ArrayList<LayoutBlock>(body.size + figures.size)
        var next = 0
        for (block in body) {
            val top = block.lines.minOf { it.top }
            while (next < figures.size && (figures[next].box?.top ?: 0f) < top) {
                out += figures[next]
                next++
            }
            out += block
        }
        while (next < figures.size) {
            out += figures[next]
            next++
        }
        return out
    }

    /** The body's blocks in reading order, with list levels set from the indents the list items use. */
    private fun bodyBlocks(body: List<LayoutLine>): List<LayoutBlock> {
        val size = median(body.map { it.height }).coerceAtLeast(MIN_HEIGHT)
        val mostlyBold = body.count { it.bold } * 2 > body.size
        val context = Body(size, mostlyBold)
        val boxes = body.map { ReadingOrder.Box(it.left, it.top, it.right, it.bottom) }
        val blocks = ArrayList<LayoutBlock>()
        // These boxes are page fractions, which are not one unit on both axes, so the gutter threshold stays at the value that
        // was tuned on them. Passing page-shape-correct boxes (A3b-001, CROSS) lets this move to ReadingOrder's default.
        for (region in ReadingOrder.blocks(boxes, minVerticalGap = LEGACY_FRACTION_GUTTER)) {
            blocks += regionBlocks(region.lines.map { body[it] }, context)
        }
        // A list item's level is the indent cluster its left edge falls in: the first indent is level 0, the next one 1, and so on.
        val indents = clusterStarts(blocks.filter { it.kind == BlockKind.LIST_ITEM }.map { blockLeft(it) })
        return blocks.map { block ->
            if (block.kind != BlockKind.LIST_ITEM) {
                block
            } else {
                val level = indents.indexOfFirst { it.contains(blockLeft(block)) }.coerceIn(0, MAX_LEVEL)
                block.copy(level = level)
            }
        }
    }

    /** Cuts one XY-cut region into blocks: tables first, then paragraphs, headings and list items at their boundaries. */
    private fun regionBlocks(lines: List<LayoutLine>, body: Body): List<LayoutBlock> {
        val blocks = ArrayList<LayoutBlock>()
        var current = ArrayList<LayoutLine>()
        fun flush() {
            if (current.isNotEmpty()) {
                blocks += classify(current.toList(), body)
                current = ArrayList()
            }
        }
        var i = 0
        while (i < lines.size) {
            val rows = tableRows(lines, i, body.size)
            if (rows > 0) {
                flush()
                blocks += LayoutBlock(BlockKind.TABLE, lines.subList(i, i + rows).toList())
                i += rows
                continue
            }
            val line = lines[i]
            val previous = current.lastOrNull()
            val startsNew = previous == null ||
                line.top - previous.bottom > PARAGRAPH_GAP * body.size ||
                body.isHeadingLike(previous) != body.isHeadingLike(line) ||
                startsItem(line.text)
            if (startsNew) flush()
            current.add(line)
            i++
        }
        flush()
        return blocks
    }

    private fun classify(run: List<LayoutLine>, body: Body): LayoutBlock {
        val text = run.joinToString(" ") { it.text }.trim()
        val heading = run.size <= 2 && run.all { body.isHeadingLike(it) } && text.length <= MAX_HEADING_CHARS &&
            !text.endsWith(".") && !text.endsWith(",") && !text.endsWith(";")
        return when {
            heading -> {
                // A line set large is levelled by how much larger than the body it is: a title is level 1, a sub-section level 3.
                // A bold line that is not large is the smallest heading level.
                val level = if (run.any { body.isLarge(it) }) {
                    when {
                        run.maxOf { it.height } / body.size >= 1.8f -> 1
                        run.maxOf { it.height } / body.size >= 1.4f -> 2
                        else -> 3
                    }
                } else {
                    BOLD_HEADING_LEVEL
                }
                LayoutBlock(BlockKind.HEADING, run, level = level)
            }

            startsItem(run.first().text) -> {
                LayoutBlock(BlockKind.LIST_ITEM, run)
            }

            else -> {
                LayoutBlock(BlockKind.PARAGRAPH, run)
            }
        }
    }

    /** The table rows that begin at [start], or 0 when the lines there are not a table. */
    private fun tableRows(lines: List<LayoutLine>, start: Int, size: Float): Int {
        val first = lines[start]
        if (first.segments.size < 2) return 0
        var count = 1
        var previous = first
        while (start + count < lines.size) {
            val next = lines[start + count]
            if (next.top - previous.bottom > PARAGRAPH_GAP * size) break
            if (!alignedRows(first, next)) break
            previous = next
            count++
        }
        return if (count >= MIN_TABLE_ROWS) count else 0
    }

    private fun alignedRows(a: LayoutLine, b: LayoutLine): Boolean {
        if (b.segments.size != a.segments.size || b.segments.size < 2) return false
        return a.segments.zip(b.segments).all { (x, y) -> abs(x.left - y.left) <= ALIGN_TOLERANCE }
    }

    private fun startsItem(text: String): Boolean = LIST_MARKER.containsMatchIn(text)

    // ------------------------------------------------------------------ columns

    /**
     * The body's blocks with their column set, and the number of columns. Only blocks narrower than 60 % of the body's span
     * can sit in a column; the rest are full width and column 0.
     */
    private fun placeColumns(blocks: List<LayoutBlock>): Pair<List<LayoutBlock>, Int> {
        if (blocks.isEmpty()) return blocks to 1
        val span = blocks.maxOf { b -> b.lines.maxOf { it.right } } - blocks.minOf { b -> b.lines.minOf { it.left } }
        val narrow = blocks.filter { blockWidth(it) < NARROW_SHARE * span }
        val accepted = clusterStarts(narrow.map { blockLeft(it) }).filter { it.size >= MIN_BLOCKS_PER_COLUMN }
        val placed = blocks.map { block ->
            val left = blockLeft(block)
            val index = if (narrow.any { it === block }) accepted.indexOfFirst { it.contains(left) } else -1
            block.copy(column = index.coerceAtLeast(0))
        }
        return placed to accepted.size.coerceAtLeast(1)
    }

    private fun blockLeft(block: LayoutBlock): Float = block.lines.minOf { it.left }

    private fun blockWidth(block: LayoutBlock): Float = block.lines.maxOf { it.right } - blockLeft(block)

    /** Groups sorted left edges into clusters, a new cluster starting at each jump of [COLUMN_TOLERANCE] or more. */
    private fun clusterStarts(values: List<Float>): List<List<Float>> {
        val clusters = ArrayList<MutableList<Float>>()
        for (value in values.sorted()) {
            val last = clusters.lastOrNull()
            if (last != null && value - last.last() <= COLUMN_TOLERANCE) last += value else clusters += mutableListOf(value)
        }
        return clusters
    }

    // ------------------------------------------------------------------ statistics

    private fun median(values: List<Float>): Float {
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }
}
