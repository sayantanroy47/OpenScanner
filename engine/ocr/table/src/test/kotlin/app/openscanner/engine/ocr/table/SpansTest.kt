// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.table

import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Merged cells in a ruled table (M1 1.22-01): a missing rule joins two cells into one that spans. */
class SpansTest {
    private val xs = listOf(0.1f, 0.4f, 0.7f, 0.9f)
    private val ys = listOf(0.1f, 0.2f, 0.3f, 0.4f)

    private fun word(text: String, left: Float, top: Float): OcrWord {
        val right = left + text.length * 0.012f
        val bottom = top + 0.025f
        val corners = listOf(Point(left, top), Point(right, top), Point(right, bottom), Point(left, bottom))
        return OcrWord(text, corners, 0.95f, 0)
    }

    private fun page(vararg words: OcrWord) = OcrPageResult("p", listOf(OcrLine(words.toList())), "en", "test", "1")

    @Test
    fun a_heading_over_two_columns_is_one_cell_that_spans_them() {
        // The first row has no rule between columns 1 and 2: "Price" is one heading over "Net" and "Gross".
        val ruling = Ruling(
            horizontals = ys.map { RuleLine(it, 0.1f, 0.9f) },
            verticals = listOf(
                RuleLine(0.1f, 0.1f, 0.4f),
                RuleLine(0.4f, 0.1f, 0.4f),
                RuleLine(0.7f, 0.2f, 0.4f),
                RuleLine(0.9f, 0.1f, 0.4f),
            ),
        )
        val table = TableStructure.recognize(
            page(
                word("Item", 0.12f, 0.13f), word("Price", 0.6f, 0.13f),
                word("Pen", 0.12f, 0.23f), word("1.00", 0.42f, 0.23f), word("1.20", 0.72f, 0.23f),
                word("Ink", 0.12f, 0.33f), word("2.00", 0.42f, 0.33f), word("2.40", 0.72f, 0.33f),
            ),
            ruling,
        )!!

        assertThat(table.rows).isEqualTo(3)
        assertThat(table.columns).isEqualTo(3)
        assertThat(table.cellAt(0, 1)).isEqualTo(TableCell(0, 1, "Price", rowSpan = 1, columnSpan = 2))
        assertThat(table.coveredBy(0, 2)).isEqualTo(table.cellAt(0, 1))
        assertThat(table.grid()[1]).isEqualTo(listOf("Pen", "1.00", "1.20"))
    }

    @Test
    fun a_label_down_two_rows_spans_them() {
        val ruling = Ruling(
            horizontals = listOf(
                RuleLine(0.1f, 0.1f, 0.9f),
                RuleLine(0.2f, 0.4f, 0.9f),
                RuleLine(0.3f, 0.1f, 0.9f),
                RuleLine(0.4f, 0.1f, 0.9f),
            ),
            verticals = xs.map { RuleLine(it, 0.1f, 0.4f) },
        )
        val table = TableStructure.recognize(
            page(
                word("Fruit", 0.12f, 0.17f), word("Apple", 0.42f, 0.13f), word("3", 0.72f, 0.13f),
                word("Pear", 0.42f, 0.23f), word("5", 0.72f, 0.23f),
                word("Veg", 0.12f, 0.33f), word("Leek", 0.42f, 0.33f), word("2", 0.72f, 0.33f),
            ),
            ruling,
        )!!

        assertThat(table.cellAt(0, 0)).isEqualTo(TableCell(0, 0, "Fruit", rowSpan = 2, columnSpan = 1))
        assertThat(table.spans).hasSize(1)
    }

    @Test
    fun a_shape_that_is_not_a_rectangle_is_not_merged() {
        // Every cell joined to its right neighbour in row 0, and (0,0) to (1,0): an L of three cells, which is a missed rule.
        val regions = Spans.regions(2, 2) { r, c, _ -> !(r == 0 && c == 0) }
        assertThat(regions.map { it.rowSpan * it.columnSpan }).containsExactly(1, 1, 1, 1)
    }

    @Test
    fun editing_a_merged_cell_keeps_its_span_and_editing_a_covered_place_edits_the_span() {
        val table =
            Table(2, 2, listOf(TableCell(0, 0, "Head", columnSpan = 2), TableCell(1, 0, "a"), TableCell(1, 1, "b")))

        val edited = TableEdit.setText(table, 0, 1, "Heading")

        assertThat(edited.cellAt(0, 0)).isEqualTo(TableCell(0, 0, "Heading", columnSpan = 2))
        assertThat(edited.cellAt(0, 1)).isNull()
    }

    @Test
    fun an_empty_row_is_taken_out_but_a_row_a_written_span_covers_is_kept() {
        val regions = listOf(
            Spans.Region(0, 0, 2, 1),
            Spans.Region(0, 1, 1, 1),
            Spans.Region(1, 1, 1, 1),
            Spans.Region(2, 0, 1, 1),
            Spans.Region(2, 1, 1, 1),
        )
        // Row 1 has nothing of its own on the right, but "Side" covers it; row 2 is empty everywhere.
        val table = Spans.trimmed(3, 2, regions, listOf("Side", "x", "", "", ""), emptyList())!!

        assertThat(table.rows).isEqualTo(2)
        assertThat(table.cellAt(0, 0)).isEqualTo(TableCell(0, 0, "Side", rowSpan = 2, columnSpan = 1))
        assertThat(table.cellAt(0, 1)).isEqualTo(TableCell(0, 1, "x"))
    }

    @Test
    fun a_cell_wrapped_onto_a_second_line_joins_its_row_and_a_row_with_an_empty_key_further_down_does_not() {
        val text = listOf(
            listOf("Item", "Notes"),
            listOf("Widget", "blue, sold"),
            listOf("", "in pairs"),
            listOf("Gadget", "red"),
            listOf("", "none left"),
        )
        // Rows sit 0.05 apart; the wrapped line is 0.025 under its row, the last row is a full pitch down.
        val centres = listOf(0.10f, 0.15f, 0.175f, 0.225f, 0.275f)

        val joined = TableStructure.joinWrapped(text, centres)

        assertThat(joined).containsExactly(
            listOf("Item", "Notes"),
            listOf("Widget", "blue, sold in pairs"),
            listOf("Gadget", "red"),
            listOf("", "none left"),
        ).inOrder()
    }
}
