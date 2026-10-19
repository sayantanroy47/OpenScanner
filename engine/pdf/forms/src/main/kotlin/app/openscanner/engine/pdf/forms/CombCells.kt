// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.viewer.PdfRect

/**
 * The boxes of a comb: a row of equal cells, one character each, as a form's comb fields and a flat form's printed boxes are laid
 * out (M4 4.1, FR-FRM-002 comb text). Cells run left to right across [rect] with no gap between them.
 */
object CombCells {
    /** The smallest cell count a comb has. */
    const val MIN_CELLS: Int = 1

    /** The largest cell count a comb has, so a row of cells stays readable on a phone. */
    const val MAX_CELLS: Int = 24

    /** The [count] cells across [rect], left to right. Empty when [count] is outside the range or the rectangle has no area. */
    fun cells(rect: PdfRect, count: Int): List<PdfRect> {
        if (count !in MIN_CELLS..MAX_CELLS || rect.isEmpty) return emptyList()
        val width = rect.width / count
        return List(count) { index ->
            val left = rect.left + index * width
            PdfRect(left, rect.top, left + width, rect.bottom)
        }
    }

    /**
     * The characters of [text] in their cells: one character per cell from the left, each cell holding at most one. Characters past
     * the last cell are dropped, so a long entry is cut rather than drawn over the next field.
     */
    fun layout(text: String, rect: PdfRect, count: Int): List<Pair<Char, PdfRect>> {
        val boxes = cells(rect, count)
        return text.take(boxes.size).mapIndexed { index, char -> char to boxes[index] }
    }
}
