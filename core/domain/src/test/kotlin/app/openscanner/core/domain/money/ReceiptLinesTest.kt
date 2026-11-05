// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A12c-107: pieces of one printed row are joined by how much of their height they share, so a slightly slanted row still joins. */
class ReceiptLinesTest {
    private fun word(text: String, left: Float, top: Float, right: Float, bottom: Float) = OcrWord(
        text = text,
        corners = listOf(Point(left, top), Point(right, top), Point(right, bottom), Point(left, bottom)),
        confidence = 0.9f,
    )

    private fun page(vararg lines: OcrLine) = OcrPageResult("p0", lines.toList(), "en", "test", "1")

    @Test
    fun a_label_and_its_amount_sharing_most_of_their_height_are_one_row() {
        // The amount sits 0.015 lower than the label, on a 0.03 letter height: half the height is shared.
        val rows = rowsOf(
            page(
                OcrLine(listOf(word("Subtotal", 0.05f, 0.300f, 0.40f, 0.330f))),
                OcrLine(listOf(word("14.00", 0.80f, 0.315f, 0.95f, 0.345f))),
            ),
        ).lines.map { it.text }

        assertThat(rows).containsExactly("Subtotal 14.00")
    }

    @Test
    fun a_piece_sharing_under_forty_percent_of_the_height_is_a_row_of_its_own() {
        // The amount sits 0.022 lower: 27 percent of the height is shared, so it is the next row down.
        val rows = rowsOf(
            page(
                OcrLine(listOf(word("Subtotal", 0.05f, 0.300f, 0.40f, 0.330f))),
                OcrLine(listOf(word("14.00", 0.80f, 0.322f, 0.95f, 0.352f))),
            ),
        ).lines.map { it.text }

        assertThat(rows).containsExactly("Subtotal", "14.00").inOrder()
    }

    @Test
    fun a_slanted_row_joins_left_to_right_and_the_next_row_stays_apart() {
        val rows = rowsOf(
            page(
                OcrLine(listOf(word("Flat", 0.05f, 0.300f, 0.20f, 0.330f), word("white", 0.22f, 0.300f, 0.36f, 0.330f))),
                OcrLine(listOf(word("4.50", 0.85f, 0.309f, 0.95f, 0.339f))),
                OcrLine(listOf(word("TOTAL", 0.05f, 0.340f, 0.20f, 0.370f))),
            ),
        ).lines.map { it.text }

        assertThat(rows).containsExactly("Flat white 4.50", "TOTAL").inOrder()
    }
}
