// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.structure

import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The OCR text in the viewer's shape (M3 5.2, FR-OCR-008): characters with boxes in points, words separated, lines ended. */
class OcrPageTextTest {
    private val size = PdfSize(width = 600f, height = 800f)

    private fun word(text: String, x0: Float, y0: Float, x1: Float, y1: Float) = OcrWord(
        text = text,
        corners = listOf(Point(x0, y0), Point(x1, y0), Point(x1, y1), Point(x0, y1)),
        confidence = 0.9f,
    )

    private fun page(vararg lines: OcrLine) = OcrPageResult(
        pageId = "p",
        lines = lines.toList(),
        languageTag = "en",
        engine = "test",
        engineVersion = "1",
    )

    @Test
    fun a_word_becomes_its_characters_sharing_the_word_box_in_points_and_a_line_ends_with_a_newline() {
        val text = page(OcrLine(listOf(word("Hi", 0.1f, 0.1f, 0.2f, 0.12f)))).toPdfPageText(size)

        assertThat(text.codePoints.toList()).containsExactly('H'.code, 'i'.code, PdfPageText.NEWLINE).inOrder()
        val first = text.box(0)
        assertThat(first.left).isWithin(1e-3f).of(60f)
        assertThat(first.right).isWithin(1e-3f).of(90f)
        assertThat(text.box(1).right).isWithin(1e-3f).of(120f)
        assertThat(text.box(0).top).isWithin(1e-3f).of(80f)
        assertThat(text.box(0).bottom).isWithin(1e-3f).of(96f)
    }

    @Test
    fun two_words_on_a_line_have_a_space_between_them() {
        val text = page(
            OcrLine(listOf(word("Hi", 0.1f, 0.1f, 0.2f, 0.12f), word("yo", 0.25f, 0.1f, 0.35f, 0.12f))),
        ).toPdfPageText(size)

        assertThat(text.codePoints.map { it.toChar() }.joinToString("")).isEqualTo("Hi yo\n")
    }

    @Test
    fun words_without_a_box_are_left_out_and_each_line_is_its_own() {
        val text = page(
            OcrLine(listOf(word("kept", 0.1f, 0.1f, 0.2f, 0.12f), OcrWord("lost", emptyList(), 0.9f))),
            OcrLine(listOf(word("next", 0.1f, 0.2f, 0.2f, 0.22f))),
        ).toPdfPageText(size)

        assertThat(text.codePoints.map { it.toChar() }.joinToString("")).isEqualTo("kept\nnext\n")
    }

    @Test
    fun a_page_of_no_size_has_no_text() {
        val text = page(OcrLine(listOf(word("Hi", 0.1f, 0.1f, 0.2f, 0.12f)))).toPdfPageText(PdfSize(0f, 800f))

        assertThat(text.size).isEqualTo(0)
    }
}
