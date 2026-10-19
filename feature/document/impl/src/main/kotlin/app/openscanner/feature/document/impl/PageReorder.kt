// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

/**
 * Where a dragged page lands (M1 1.5-13).
 *
 * A grid reorder is a gesture on top of a layout: the finger drags one cell, and the answer to "where did it go" is
 * whichever cell is under the dragged cell's centre when the finger lifts. That answer is arithmetic over the cells'
 * rectangles, so it lives here, away from Compose, where it can be tested with plain numbers.
 */
internal object PageReorder {
    /** One cell of the grid in the grid's own coordinates. */
    data class Cell(val index: Int, val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val centreX: Float get() = (left + right) / 2f
        val centreY: Float get() = (top + bottom) / 2f
        fun contains(x: Float, y: Float): Boolean = x >= left && x < right && y >= top && y < bottom
    }

    /**
     * The index the page [from] moves to when it is dropped with its centre at ([x], [y]).
     *
     * The cell under the point wins. A point in a gutter, or beyond the visible cells, goes to the nearest cell by
     * centre distance, so a drop never silently does nothing because the finger was a few pixels off a cell. A drop
     * beyond the last visible cell lands on that cell, which is the "move to the end" the user means.
     */
    fun target(cells: List<Cell>, x: Float, y: Float, from: Int): Int {
        if (cells.isEmpty()) return from
        cells.firstOrNull { it.contains(x, y) }?.let { return it.index }
        return cells.minBy { (it.centreX - x) * (it.centreX - x) + (it.centreY - y) * (it.centreY - y) }.index
    }

    /** True when a drag stayed within [slop] pixels of where it began: a long press, not a move. */
    fun isTap(dx: Float, dy: Float, slop: Float): Boolean = dx * dx + dy * dy <= slop * slop
}
