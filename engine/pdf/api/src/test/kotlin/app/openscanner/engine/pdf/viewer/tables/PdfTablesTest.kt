// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer.tables

import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfTablesTest {
    /** A word on the page: its text, its left edge and its line's top. Characters are 6 points wide and 12 high. */
    private data class Word(val text: String, val left: Float, val top: Float)

    private fun pageOf(vararg words: Word): PdfPageText {
        val codes = ArrayList<Int>()
        val boxes = ArrayList<Float>()
        for (word in words) {
            word.text.codePoints().toArray().forEachIndexed { column, cp ->
                codes += cp
                val left = word.left + column * 6f
                boxes += listOf(left, word.top, left + 6f, word.top + 12f)
            }
        }
        return PdfPageText(codes.toIntArray(), boxes.toFloatArray())
    }

    /** A 2 by 3 grid of words, columns at 50, 200 and 350 points, rows at 100 and 120. */
    private val grid = pageOf(
        Word("Item", 50f, 100f), Word("Qty", 200f, 100f), Word("Price", 350f, 100f),
        Word("Pens", 50f, 120f), Word("12", 200f, 120f), Word("3.50", 350f, 120f),
    )

    private val whole = PdfRect(0f, 0f, 612f, 792f)

    @Test
    fun a_grid_of_words_is_read_as_rows_and_columns() {
        val table = PdfTables.detect(grid, whole)

        assertThat(table.rows).containsExactly(
            listOf("Item", "Qty", "Price"),
            listOf("Pens", "12", "3.50"),
        ).inOrder()
        assertThat(table.columnCount).isEqualTo(3)
    }

    @Test
    fun a_selection_takes_only_the_text_inside_it() {
        // The first row is at 100..112; the selection covers the second row and the first column only.
        val table = PdfTables.detect(grid, PdfRect(40f, 115f, 120f, 140f))

        assertThat(table.rows).containsExactly(listOf("Pens")).inOrder()
    }

    @Test
    fun an_empty_selection_is_an_empty_table() {
        assertThat(PdfTables.detect(grid, PdfRect(10f, 10f, 10f, 10f)).isEmpty).isTrue()
    }

    @Test
    fun a_selection_with_no_text_in_it_is_an_empty_table() {
        assertThat(PdfTables.detect(grid, PdfRect(400f, 600f, 500f, 700f)).rows).isEmpty()
    }

    @Test
    fun words_on_one_line_separated_by_a_small_gap_stay_in_one_cell() {
        // The space is a character of the line, as it is in a page's text; the gap after it is smaller than a font height.
        val page = pageOf(Word("Net ", 50f, 100f), Word("total", 80f, 100f), Word("9", 200f, 100f))

        val table = PdfTables.detect(page, whole)

        assertThat(table.rows.single()).containsExactly("Net total", "9").inOrder()
    }

    @Test
    fun a_wide_gap_splits_cells_even_inside_a_line() {
        val page = pageOf(Word("A", 50f, 100f), Word("B", 300f, 100f))

        val table = PdfTables.detect(page, whole)

        assertThat(table.rows.single()).containsExactly("A", "B").inOrder()
    }

    @Test
    fun a_row_with_fewer_cells_is_padded_by_the_export_not_the_detection() {
        val page = pageOf(
            Word("H1", 50f, 100f), Word("H2", 200f, 100f),
            Word("only", 50f, 120f),
        )

        val table = PdfTables.detect(page, whole)

        assertThat(table.rows[1]).containsExactly("only", "").inOrder()
        assertThat(table.columnCount).isEqualTo(2)
    }

    @Test
    fun a_table_knows_its_size_and_whether_it_has_any_text() {
        val blank = PdfTable(listOf(listOf("", "")))

        assertThat(blank.isEmpty).isTrue()
        assertThat(PdfTable(listOf(listOf("x"))).isEmpty).isFalse()
        assertThat(PdfTable(emptyList()).columnCount).isEqualTo(0)
    }
}
