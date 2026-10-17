// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.layout

/**
 * A run of text inside a line, between two wide spaces. A table cell is usually one segment; an ordinary sentence is one
 * segment too. Boxes are page fractions, top-left origin, as everywhere in the OCR contract.
 */
data class LayoutSegment(val left: Float, val right: Float, val text: String)

/**
 * One line of a page: its text, its box, and the segments the text falls into.
 *
 * Nothing here says where the text came from. An OCR line and a line of a PDF's own text layer are both reduced to this
 * shape by an adapter, so the analyser is the same for a scan and for a born-digital document (M1 1.8, M3 5.2).
 */
data class LayoutLine(
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val segments: List<LayoutSegment> = listOf(LayoutSegment(left, right, text)),
    /** True when most of the line's characters are set in a bold font (M3 5.2). False when the source does not say. */
    val bold: Boolean = false,
) {
    val height: Float get() = bottom - top
    val width: Float get() = right - left
}

/** A box on a page, as page fractions, top-left origin. */
data class LayoutBox(val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * A page's lines, in no particular order, and the boxes of its pictures ([figures]). The analyser decides the order. A line whose
 * centre lies inside a figure is taken to be the figure's own text (a label on a diagram), not body text.
 */
data class LayoutPage(val lines: List<LayoutLine>, val figures: List<LayoutBox> = emptyList())

/**
 * What a block of a page is. [HEADER] and [FOOTER] are kept in the output so a reader can skip them, not dropped. [FIGURE] is a
 * picture: its box is set, and [LayoutBlock.lines] holds the text that sits on it.
 */
enum class BlockKind { PARAGRAPH, HEADING, LIST_ITEM, TABLE, FIGURE, HEADER, FOOTER }

/**
 * One block of a page: a paragraph, a heading, a list item, a table, or a running header or footer.
 *
 * [level] is the heading level (1 is the largest, 3 the smallest) for a heading, and the nesting depth (0 at the outermost)
 * for a list item; it is 0 for the other kinds. [column] is the column the block sits in, counting from the left; full-width
 * blocks and single-column pages are column 0.
 */
data class LayoutBlock(
    val kind: BlockKind,
    val lines: List<LayoutLine>,
    val level: Int = 0,
    val column: Int = 0,
    /** A figure's box; null for every other kind. */
    val box: LayoutBox? = null,
) {
    /** The block's text, lines joined by a space. For a table this is the cells run together; use [rows] for the cells. */
    val text: String get() = lines.joinToString(" ") { it.text }

    /** A table's rows, each a list of cell texts. Empty for every other kind. */
    val rows: List<List<String>>
        get() = if (kind == BlockKind.TABLE) lines.map { line -> line.segments.map { it.text } } else emptyList()
}

/**
 * One page's analysis: its blocks in reading order (headers first, the body in reading order, footers last), and how many
 * columns the body is set in.
 */
data class PageLayout(val pageIndex: Int, val blocks: List<LayoutBlock>, val columns: Int) {
    /** Every line of the page in reading order, headers and footers included. */
    val lines: List<LayoutLine> get() = blocks.flatMap { it.lines }

    /**
     * The body's text in reading order, without headers, footers and the text on pictures: what a reflow or a TXT export reads.
     * A picture's own text is still on [blocks] for a reader that wants it.
     */
    val bodyText: String
        get() = blocks.filter { it.kind != BlockKind.HEADER && it.kind != BlockKind.FOOTER && it.kind != BlockKind.FIGURE }
            .joinToString("\n") { it.text }

    /** The headings in reading order. */
    val headings: List<LayoutBlock> get() = blocks.filter { it.kind == BlockKind.HEADING }
}

/** The analysis of a whole document, one entry per page in page order. */
data class DocumentLayout(val pages: List<PageLayout>) {
    /** The headings of the whole document in order, each with its page index: the material for auto bookmarks. */
    fun headings(): List<Pair<Int, LayoutBlock>> = pages.flatMap { page -> page.headings.map { page.pageIndex to it } }
}

/**
 * The layout analyser (ARD 12.1, FR-OCR-011, FR-AI-017).
 *
 * The interface takes the page's lines and returns their structure. The implementation in this build is geometric
 * ([HeuristicLayoutEngine]); a model-backed analyser that also reads page images would implement the same interface.
 */
interface LayoutEngine {
    fun analyze(pages: List<LayoutPage>): DocumentLayout
}
