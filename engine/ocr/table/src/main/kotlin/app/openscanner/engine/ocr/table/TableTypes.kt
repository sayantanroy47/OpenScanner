// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.table

import kotlinx.serialization.Serializable

/**
 * One cell of a table (M1 1.22-01).
 *
 * [row] and [column] are zero-based; a cell that spans several is written at its top-left and says how far it reaches in
 * [rowSpan] and [columnSpan], and the cells it covers are not in the table.
 */
@Serializable
data class TableCell(
    val row: Int,
    val column: Int,
    val text: String,
    val rowSpan: Int = 1,
    val columnSpan: Int = 1,
)

/**
 * A table read off a page.
 *
 * [box] is where it sits on the page as `[left, top, right, bottom]` fractions, which is what a result view draws it over.
 * [ruled] says whether its structure came from drawn lines (exact) or from how the words are laid out (inferred), which the
 * screen tells the person because the second can be wrong in a way the first cannot.
 */
@Serializable
data class Table(
    val rows: Int,
    val columns: Int,
    val cells: List<TableCell>,
    val box: List<Float> = emptyList(),
    val ruled: Boolean = false,
) {
    /** The text of every cell as a [rows] x [columns] grid, empty where there is none; a spanning cell's text is at its top-left. */
    fun grid(): List<List<String>> {
        val out = List(rows) { MutableList(columns) { "" } }
        for (cell in cells) {
            if (cell.row in 0 until rows && cell.column in 0 until columns) out[cell.row][cell.column] = cell.text
        }
        return out
    }

    /** The cells that span more than one row or column, which a spreadsheet writes as merged ranges. */
    val spans: List<TableCell> get() = cells.filter { it.rowSpan > 1 || it.columnSpan > 1 }

    /** The spanning cell that covers ([row], [column]) without starting there, or null: that place shows the span's text. */
    fun coveredBy(row: Int, column: Int): TableCell? = spans.firstOrNull {
        row in it.row until it.row + it.rowSpan && column in it.column until it.column + it.columnSpan &&
            !(row == it.row && column == it.column)
    }

    /** The cell at ([row], [column]) or null when nothing is written there. */
    fun cellAt(row: Int, column: Int): TableCell? = cells.firstOrNull { it.row == row && it.column == column }

    companion object {
        /** A table made from a grid of text, with no spans. */
        fun of(grid: List<List<String>>, box: List<Float> = emptyList(), ruled: Boolean = false): Table {
            val columns = grid.maxOfOrNull { it.size } ?: 0
            val cells = grid.flatMapIndexed { r, row ->
                row.mapIndexedNotNull { c, text -> if (text.isEmpty()) null else TableCell(r, c, text) }
            }
            return Table(grid.size, columns, cells, box, ruled)
        }
    }
}

/**
 * A straight line found on the page, as fractions of its width and height: horizontal when [from] and [to] are x positions
 * at height [at], vertical when they are y positions at x [at].
 */
data class RuleLine(val at: Float, val from: Float, val to: Float) {
    val length: Float get() = to - from
}

/** The ruled lines of a page: the ink that draws a table's grid. */
data class Ruling(val horizontals: List<RuleLine>, val verticals: List<RuleLine>)
