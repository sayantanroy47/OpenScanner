// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.table

/**
 * Cells that span (M1 1.22-01): the regions of a ruled grid whose inner edges are not drawn, and the table they make.
 *
 * A region is joined across every missing edge. Only a **rectangle** becomes a spanning cell; a joined shape that is not one
 * (an L, which a real table does not draw, but a rule the detector missed does) is left as its separate cells, so a missed line
 * never invents a merge the page does not have.
 */
internal object Spans {
    class Region(val row: Int, val column: Int, val rowSpan: Int, val columnSpan: Int) {
        fun cells(): List<Pair<Int, Int>> =
            (row until row + rowSpan).flatMap { r -> (column until column + columnSpan).map { c -> r to c } }
    }

    /**
     * The regions of a [rows] x [columns] grid. [edge] says whether the right edge (`right = true`) or the bottom edge of a cell is
     * drawn; it is asked only for inner edges.
     */
    fun regions(rows: Int, columns: Int, edge: (row: Int, column: Int, right: Boolean) -> Boolean): List<Region> {
        val parent = IntArray(rows * columns) { it }
        fun find(i: Int): Int {
            var x = i
            while (parent[x] != x) {
                parent[x] = parent[parent[x]]
                x = parent[x]
            }
            return x
        }
        fun join(a: Int, b: Int) {
            parent[find(a)] = find(b)
        }
        for (r in 0 until rows) {
            for (c in 0 until columns) {
                if (c + 1 < columns && !edge(r, c, true)) join(r * columns + c, r * columns + c + 1)
                if (r + 1 < rows && !edge(r, c, false)) join(r * columns + c, (r + 1) * columns + c)
            }
        }
        val groups = (0 until rows * columns).groupBy { find(it) }.values
        return groups.flatMap { members ->
            val rs = members.map { it / columns }
            val cs = members.map { it % columns }
            val top = rs.min()
            val left = cs.min()
            val height = rs.max() - top + 1
            val width = cs.max() - left + 1
            if (height * width == members.size) {
                listOf(Region(top, left, height, width))
            } else {
                members.map { Region(it / columns, it % columns, 1, 1) }
            }
        }.sortedWith(compareBy({ it.row }, { it.column }))
    }

    /**
     * The table of [regions] with [texts], without the rows and columns where nothing is written: a row (or column) is kept when
     * some region covering it has text. A spanning cell shrinks by the rows and columns taken out from under it; one left with
     * no text, or with nothing under it, is dropped. Null when nothing is written at all.
     */
    fun trimmed(rows: Int, columns: Int, regions: List<Region>, texts: List<String>, box: List<Float>): Table? {
        val keepRow = BooleanArray(rows)
        val keepColumn = BooleanArray(columns)
        regions.forEachIndexed { i, region ->
            if (texts[i].isBlank()) return@forEachIndexed
            for (r in region.row until region.row + region.rowSpan) keepRow[r] = true
            for (c in region.column until region.column + region.columnSpan) keepColumn[c] = true
        }
        val newRow = IntArray(rows)
        val newColumn = IntArray(columns)
        var n = 0
        for (r in 0 until rows) newRow[r] = if (keepRow[r]) n++ else -1
        val keptRows = n
        n = 0
        for (c in 0 until columns) newColumn[c] = if (keepColumn[c]) n++ else -1
        val keptColumns = n
        if (keptRows == 0 || keptColumns == 0) return null
        val cells = regions.mapIndexedNotNull { i, region ->
            val text = texts[i]
            if (text.isBlank()) return@mapIndexedNotNull null
            val rowsUnder = (region.row until region.row + region.rowSpan).map { newRow[it] }.filter { it >= 0 }
            val columnsUnder = (region.column until region.column + region.columnSpan).map { newColumn[it] }.filter {
                it >=
                    0
            }
            TableCell(rowsUnder.first(), columnsUnder.first(), text, rowsUnder.size, columnsUnder.size)
        }
        return Table(keptRows, keptColumns, cells, box, ruled = true)
    }
}
