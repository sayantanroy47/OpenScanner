// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer.tables

import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import kotlin.math.max
import kotlin.math.min

/**
 * A table read from a rectangle of a page (FR-VWR-015): rows of cells, every row as wide as the table's columns.
 *
 * The rows and columns come from the text's positions, not from ruling lines: a row is a band of text lines that overlap
 * vertically, a cell is text separated from its neighbour by more than a font size, and a column is a band of x positions that
 * cells share. Ruled tables and tables set with tabs both come out this way; a table with ragged text may not, and the person
 * can see that in the preview before exporting.
 */
data class PdfTable(val rows: List<List<String>>) {
    val columnCount: Int get() = rows.maxOfOrNull { it.size } ?: 0

    val isEmpty: Boolean get() = rows.isEmpty() || rows.all { row -> row.all { it.isEmpty() } }
}

object PdfTables {
    /** A cell breaks from the next one at a horizontal gap of this many font heights. */
    private const val CELL_GAP = 1.0f

    /** Two columns are one column when their spans overlap or are this many font heights apart. */
    private const val COLUMN_GAP = 0.5f

    /**
     * The table in [selection] (points from the page's top-left). Characters count when their centre is inside it. An empty
     * selection, or one with no text in it, is an empty table.
     */
    fun detect(text: PdfPageText, selection: PdfRect): PdfTable {
        if (selection.isEmpty) return PdfTable(emptyList())
        val inside = (0 until text.size).filter { index ->
            val code = text.codePoints[index]
            if (code == PdfPageText.NEWLINE) return@filter false
            val box = text.box(index)
            if (box.isEmpty) return@filter false
            val cx = (box.left + box.right) / 2f
            val cy = (box.top + box.bottom) / 2f
            cx >= selection.left && cx <= selection.right && cy >= selection.top && cy <= selection.bottom
        }
        if (inside.isEmpty()) return PdfTable(emptyList())

        val rows = rowsOf(text, inside).map { row -> cellsOf(text, row) }.filter { it.isNotEmpty() }
        if (rows.isEmpty()) return PdfTable(emptyList())
        val bands = columnBands(rows)
        val grid = rows.map { cells ->
            val out = MutableList(bands.size) { "" }
            for (cell in cells) {
                val band = bandOf(bands, cell.centre)
                out[band] = listOf(out[band], cell.text).filter { it.isNotEmpty() }.joinToString(" ")
            }
            out.toList()
        }
        return PdfTable(grid)
    }

    /** A cell of text: its characters' text and the box it covers. */
    private class Cell(val text: String, val left: Float, val right: Float, val top: Float, val bottom: Float) {
        val centre: Float get() = (left + right) / 2f
    }

    /**
     * The characters grouped into rows, top to bottom. Two characters share a row when their vertical spans overlap by half a
     * height or more; each row is sorted left to right.
     */
    private fun rowsOf(text: PdfPageText, indices: List<Int>): List<List<Int>> {
        val sorted = indices.sortedWith(compareBy({ text.box(it).top }, { text.box(it).left }))
        val rows = ArrayList<MutableList<Int>>()
        var rowTop = Float.MAX_VALUE
        var rowBottom = -Float.MAX_VALUE
        for (index in sorted) {
            val box = text.box(index)
            val overlap = min(rowBottom, box.bottom) - max(rowTop, box.top)
            val height = min(rowBottom - rowTop, box.bottom - box.top)
            val same = rows.isNotEmpty() && height > 0f && overlap >= height / 2f
            if (same) {
                rows.last() += index
                rowTop = min(rowTop, box.top)
                rowBottom = max(rowBottom, box.bottom)
            } else {
                rows += mutableListOf(index)
                rowTop = box.top
                rowBottom = box.bottom
            }
        }
        return rows.map { row -> row.sortedBy { text.box(it).left } }
    }

    /** The cells of one row: a new cell where the gap to the previous character is more than [CELL_GAP] font heights. */
    private fun cellsOf(text: PdfPageText, row: List<Int>): List<Cell> {
        val cells = ArrayList<Cell>()
        val chars = StringBuilder()
        var left = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        var previous: PdfRect? = null

        fun flush() {
            val value = chars.toString().trim().replace(Regex("\\s+"), " ")
            if (value.isNotEmpty()) cells += Cell(value, left, right, top, bottom)
            chars.setLength(0)
            left = Float.MAX_VALUE
            right = -Float.MAX_VALUE
            top = Float.MAX_VALUE
            bottom = -Float.MAX_VALUE
        }

        for (index in row) {
            val box = text.box(index)
            val before = previous
            if (before != null) {
                val gap = box.left - before.right
                val height = max(box.height, before.height).coerceAtLeast(1f)
                if (gap > height * CELL_GAP) flush()
            }
            chars.appendCodePoint(text.codePoints[index])
            left = min(left, box.left)
            right = max(right, box.right)
            top = min(top, box.top)
            bottom = max(bottom, box.bottom)
            previous = box
        }
        flush()
        return cells
    }

    /** The columns: the merged horizontal spans of every cell, in x order. */
    private fun columnBands(rows: List<List<Cell>>): List<PdfRect> {
        val spans = rows.flatten().map { PdfRect(it.left, it.top, it.right, it.bottom) }.sortedBy { it.left }
        val bands = ArrayList<PdfRect>()
        for (span in spans) {
            val last = bands.lastOrNull()
            val tolerance = COLUMN_GAP * max(span.height, last?.height ?: 0f).coerceAtLeast(1f)
            if (last != null && span.left <= last.right + tolerance) {
                bands[bands.lastIndex] = PdfRect(last.left, last.top, max(last.right, span.right), last.bottom)
            } else {
                bands += span
            }
        }
        return bands
    }

    /** The column a cell's centre falls in, or the nearest one when it falls between two. */
    private fun bandOf(bands: List<PdfRect>, x: Float): Int {
        var best = 0
        var bestDistance = Float.MAX_VALUE
        for ((index, band) in bands.withIndex()) {
            val distance = when {
                x < band.left -> band.left - x
                x > band.right -> x - band.right
                else -> 0f
            }
            if (distance < bestDistance) {
                best = index
                bestDistance = distance
            }
        }
        return best
    }
}
