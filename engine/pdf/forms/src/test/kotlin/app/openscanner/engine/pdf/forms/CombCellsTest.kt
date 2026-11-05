// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CombCellsTest {
    private val rect = PdfRect(0f, 0f, 30f, 10f)

    @Test
    fun `a comb is equal cells across the box, left to right`() {
        assertThat(CombCells.cells(rect, 3)).containsExactly(
            PdfRect(0f, 0f, 10f, 10f),
            PdfRect(10f, 0f, 20f, 10f),
            PdfRect(20f, 0f, 30f, 10f),
        ).inOrder()
    }

    @Test
    fun `each character takes one cell, as a string`() {
        assertThat(CombCells.layout("AB", rect, 3).map { it.first }).containsExactly("A", "B").inOrder()
    }

    @Test
    fun `a character outside the basic plane stays whole in its cell`() {
        val emoji = "\uD83D\uDE00" // U+1F600, two UTF-16 units
        val cells = CombCells.layout("${emoji}A", rect, 2)
        assertThat(cells.map { it.first }).containsExactly(emoji, "A").inOrder()
    }

    @Test
    fun `a long entry is cut at the last cell, and a count out of range lays out nothing`() {
        assertThat(CombCells.layout("WXYZ", rect, 2).map { it.first }).containsExactly("W", "X").inOrder()
        assertThat(CombCells.layout("A", rect, 0)).isEmpty()
        assertThat(CombCells.layout("A", rect, CombCells.MAX_CELLS + 1)).isEmpty()
    }
}
