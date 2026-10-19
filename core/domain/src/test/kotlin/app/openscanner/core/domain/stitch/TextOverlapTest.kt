// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stitch

import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The overlap of two pieces of a roll, read from their text (M1 1.18-02). */
class TextOverlapTest {
    /** A piece [rows] tall whose lines are [texts], the first at row [first] and one every [pitch] rows. */
    private fun piece(texts: List<String>, rows: Int, first: Int, pitch: Int = 40): OcrPageResult {
        val lines = texts.mapIndexed { i, text ->
            val top = (first + i * pitch).toFloat() / rows
            val bottom = top + 20f / rows
            val box = listOf(Point(0.1f, top), Point(0.9f, top), Point(0.9f, bottom), Point(0.1f, bottom))
            OcrLine(listOf(OcrWord(text, box, 0.9f)))
        }
        return OcrPageResult("p", lines, "en", "test", "1")
    }

    private val roll = listOf(
        "MILK 1L", "BREAD WHOLE", "EGGS 12", "COFFEE BEANS", "APPLES 1KG", "RICE 2KG", "OLIVE OIL", "TOTAL 41.20",
    )

    @Test
    fun the_lines_at_the_top_of_the_lower_piece_name_the_overlap() {
        // The roll's lines are 40 rows apart from row 20. The upper piece is rows 0-299 (lines 0-6), the lower starts at row
        // 180 (lines 4-7): 120 rows of overlap.
        val upper = piece(roll.take(7), rows = 300, first = 20)
        val lower = piece(roll.drop(4), rows = 300, first = 20 + 4 * 40 - 180)

        assertThat(TextOverlap.estimate(upper, lower, 300, 300)).isEqualTo(120)
    }

    @Test
    fun a_cut_line_at_either_edge_is_passed_over() {
        // The upper piece's last line and the lower piece's first are cut by the frame and read wrongly. The lower piece
        // starts at roll row 140 (line 3): 160 rows of overlap.
        val upper = piece(roll.take(6) + "OLIVE 0", rows = 300, first = 20)
        val lower = piece(listOf("FFEE BEANS") + roll.drop(4), rows = 300, first = 20 + 3 * 40 - 140)

        assertThat(TextOverlap.estimate(upper, lower, 300, 300)).isEqualTo(160)
    }

    @Test
    fun pieces_with_nothing_in_common_or_one_line_in_common_give_nothing() {
        val upper = piece(roll.take(4), rows = 300, first = 20)
        assertThat(TextOverlap.estimate(upper, piece(listOf("TAXI", "HOTEL ROOM"), 300, 20), 300, 300)).isNull()
        assertThat(TextOverlap.estimate(upper, piece(listOf("COFFEE BEANS", "PEARS"), 300, 20), 300, 300)).isNull()
    }
}
