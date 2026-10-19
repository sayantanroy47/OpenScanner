// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.table

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Changing a table by hand (M1 1.22-02): the result view's cell edits, and adding or taking out a row or a column when the
 * structure was read wrongly. Each returns a new table. A spanning cell keeps its span when its text is edited, and is split back into
 * single cells by an insert or a delete, which would otherwise have to decide whether the new row belongs inside the span.
 */
object TableEdit {
    /** [table] with the cell at ([row], [column]) reading [text]. An empty text clears it. Out-of-range places change nothing. */
    fun setText(table: Table, row: Int, column: Int, text: String): Table {
        if (row !in 0 until table.rows || column !in 0 until table.columns) return table
        // Editing inside a span edits the span: its text lives at its top-left.
        val anchor = table.coveredBy(row, column)
        val r = anchor?.row ?: row
        val c = anchor?.column ?: column
        val span = table.cellAt(r, c)?.takeIf { it.rowSpan > 1 || it.columnSpan > 1 } ?: anchor
        val others = table.cells.filterNot { it.row == r && it.column == c }
        val edited = if (text.isEmpty()) {
            others
        } else {
            others + TableCell(r, c, text, span?.rowSpan ?: 1, span?.columnSpan ?: 1)
        }
        return table.copy(cells = edited.sortedWith(compareBy({ it.row }, { it.column })))
    }

    /** A new empty row at [at] (0 puts it first; [Table.rows] last). */
    fun insertRow(table: Table, at: Int): Table {
        val index = at.coerceIn(0, table.rows)
        val grid = table.grid().map { it.toMutableList() }.toMutableList()
        grid.add(index, MutableList(table.columns) { "" })
        return reshape(table, grid)
    }

    /** [table] without row [at]; the last row of a table is never removed. */
    fun deleteRow(table: Table, at: Int): Table {
        if (at !in 0 until table.rows || table.rows == 1) return table
        val grid = table.grid().map { it.toMutableList() }.toMutableList()
        grid.removeAt(at)
        return reshape(table, grid)
    }

    /** A new empty column at [at]. */
    fun insertColumn(table: Table, at: Int): Table {
        val index = at.coerceIn(0, table.columns)
        val grid = table.grid().map { row -> row.toMutableList().also { it.add(index, "") } }.toMutableList()
        return reshape(table, grid)
    }

    /** [table] without column [at]; the last column of a table is never removed. */
    fun deleteColumn(table: Table, at: Int): Table {
        if (at !in 0 until table.columns || table.columns == 1) return table
        val grid = table.grid().map { row -> row.toMutableList().also { it.removeAt(at) } }.toMutableList()
        return reshape(table, grid)
    }

    private fun reshape(table: Table, grid: List<List<String>>): Table {
        val columns = grid.maxOfOrNull { it.size } ?: 0
        val cells = grid.flatMapIndexed { r, row ->
            row.mapIndexedNotNull { c, text -> if (text.isEmpty()) null else TableCell(r, c, text) }
        }
        return Table(grid.size, columns, cells, table.box, table.ruled)
    }
}

/**
 * The `table.json` record: a page's tables as the person last saw them.
 *
 * Versioned from the first release, with unknown keys ignored, for the reason `ocr.json` is: a record written by a newer
 * build must still open in an older one.
 */
@Serializable
data class TableDocument(
    val version: Int = CURRENT_VERSION,
    val pageId: String,
    val tables: List<Table> = emptyList(),
    /** True once a person changed a cell or the structure, which stops a later read of the page replacing the table. */
    val userEdited: Boolean = false,
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

/** Reads and writes `table.json`. */
object TableCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encode(document: TableDocument): String = json.encodeToString(TableDocument.serializer(), document)

    /** The record, or null for anything unreadable: a damaged file is "no table yet", never a reason to refuse the document. */
    fun decode(text: String): TableDocument? =
        runCatching { json.decodeFromString(TableDocument.serializer(), text) }.getOrNull()
}
