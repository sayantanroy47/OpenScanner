// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.engine.pdf.PlacedText
import app.openscanner.engine.pdf.ReportPage

/** A column of a report table: its heading, its share of the width, and whether its figures are right-aligned. */
data class ReportColumn(val heading: String, val weight: Float, val alignRight: Boolean = false)

/**
 * The layout of a report's text pages (M2 6.2-04, FR-AI-012, FR-AI-013): a title, a summary, and a table that runs over as many pages as its
 * rows need, with its heading repeated on each page. It is pure, so the layout is tested without a device; the engine draws the pages it
 * returns ([MuPdfReportWriter]).
 *
 * Text width is estimated from the character count, since the layout runs without fonts: a cell is cut to its column's width with an
 * ellipsis, which keeps every row on one line. The engine draws with the device's fonts at the same positions.
 */
object ReportLayout {
    const val PAGE_WIDTH: Float = 595f
    const val PAGE_HEIGHT: Float = 842f
    const val MARGIN: Float = 48f
    const val ROW_HEIGHT: Float = 18f
    const val TITLE_SIZE: Float = 20f
    const val BODY_SIZE: Float = 10f

    /** A summary line is placed only while this many rows fit below it: the table heading and its first row. */
    private const val SUMMARY_ROOM_ROWS: Int = 3
    private const val CHAR_WIDTH: Float = 0.55f
    private const val CELL_PADDING: Float = 6f
    private const val ELLIPSIS: String = "…"

    /**
     * The pages of a report: [title] and [subtitle] at the top of the first page, [summary] as label and value lines beneath them,
     * then the [columns] table with [rows] and [footer] rows (the totals) at its foot.
     */
    fun paginate(
        title: String,
        subtitle: String,
        summary: List<Pair<String, String>>,
        columns: List<ReportColumn>,
        rows: List<List<String>>,
        footer: List<List<String>> = emptyList(),
    ): List<ReportPage> {
        require(columns.isNotEmpty()) { "a report table needs at least one column" }
        val usable = PAGE_WIDTH - 2 * MARGIN
        val weightSum = columns.sumOf { it.weight.toDouble() }.toFloat()
        val widths = columns.map { it.weight / weightSum * usable }
        val lefts = widths.runningFold(MARGIN) { x, w -> x + w }.dropLast(1)
        val bottom = PAGE_HEIGHT - MARGIN

        val pages = ArrayList<ReportPage>()
        var texts = ArrayList<PlacedText>()
        var rules = ArrayList<Float>()
        var y = MARGIN
        // The summary lines not yet on a page. A summary longer than the page runs on to the next one, before the table heading.
        val summaryLeft = summary.toMutableList()

        fun finishPage() {
            pages += ReportPage(texts = texts.toList(), rules = rules.toList())
        }

        fun startPage(first: Boolean) {
            texts = ArrayList()
            rules = ArrayList()
            y = MARGIN + TITLE_SIZE
            if (first) {
                texts += PlacedText(title, MARGIN, y, TITLE_SIZE, bold = true)
                y += ROW_HEIGHT
                texts += PlacedText(subtitle, MARGIN, y, BODY_SIZE, bold = false)
                y += ROW_HEIGHT
            }
            while (summaryLeft.isNotEmpty() && y + ROW_HEIGHT * SUMMARY_ROOM_ROWS <= bottom) {
                val (label, value) = summaryLeft.removeAt(0)
                texts += PlacedText(label, MARGIN, y, BODY_SIZE, bold = false)
                texts += PlacedText(value, PAGE_WIDTH - MARGIN, y, BODY_SIZE, bold = true, alignRight = true)
                y += ROW_HEIGHT
            }
            if (summaryLeft.isNotEmpty()) {
                finishPage()
                startPage(first = false)
                return
            }
            if (first) y += ROW_HEIGHT / 2
            columns.forEachIndexed { index, column ->
                texts += cell(column.heading, lefts[index], widths[index], y, column.alignRight, bold = true)
            }
            y += ROW_HEIGHT / 2
            rules += y
            y += ROW_HEIGHT / 2
        }

        startPage(first = true)
        fun rowAt(values: List<String>, bold: Boolean) {
            if (y + ROW_HEIGHT > bottom) {
                finishPage()
                startPage(first = false)
            }
            columns.forEachIndexed { index, column ->
                texts += cell(values.getOrElse(index) { "" }, lefts[index], widths[index], y, column.alignRight, bold)
            }
            y += ROW_HEIGHT
        }
        rows.forEach { rowAt(it, bold = false) }
        if (footer.isNotEmpty()) {
            // The rule above the totals goes on the page the first total is on, so a total is never left without it.
            if (y + ROW_HEIGHT / 2 + ROW_HEIGHT > bottom) {
                finishPage()
                startPage(first = false)
            }
            y += ROW_HEIGHT / 2
            rules += y - ROW_HEIGHT / 2
            footer.forEach { rowAt(it, bold = true) }
        }
        finishPage()
        return pages
    }

    /** One table cell: its text, cut to the column's width, at the row's baseline. */
    private fun cell(text: String, left: Float, width: Float, baseline: Float, alignRight: Boolean, bold: Boolean): PlacedText {
        val room = width - 2 * CELL_PADDING
        val maxChars = (room / (BODY_SIZE * CHAR_WIDTH)).toInt().coerceAtLeast(1)
        val shown = if (text.length <= maxChars) text else text.take(maxChars - 1) + ELLIPSIS
        return if (alignRight) {
            PlacedText(shown, left + width - CELL_PADDING, baseline, BODY_SIZE, bold, alignRight = true)
        } else {
            PlacedText(shown, left + CELL_PADDING, baseline, BODY_SIZE, bold)
        }
    }
}
