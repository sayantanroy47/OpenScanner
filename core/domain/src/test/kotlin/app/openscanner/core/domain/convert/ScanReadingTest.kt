// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The text of a scanned page as the review shows it, and how an edit to it is laid out again (A5-009, G-005). */
class ScanReadingTest {
    private fun word(text: String, left: Float, top: Float, confidence: Float) = OcrWord(
        text = text,
        corners = listOf(Point(left, top), Point(left + 0.1f, top), Point(left + 0.1f, top + 0.04f), Point(left, top + 0.04f)),
        confidence = confidence,
    )

    private fun page(vararg lines: List<OcrWord>): OcrPageResult = OcrPageResult(
        pageId = "0",
        lines = lines.map { OcrLine(it) },
        languageTag = "en",
        engine = "test",
        engineVersion = "1",
    )

    @Test
    fun the_text_has_one_line_a_line_of_the_page_and_marks_the_words_read_with_less_confidence() {
        val scanned = scannedPageOf(
            0,
            595f,
            842f,
            page(
                listOf(word("Clear", 0.1f, 0.1f, 0.95f), word("blurry", 0.3f, 0.1f, 0.2f)),
                listOf(word("Second", 0.1f, 0.2f, 0.9f)),
            ),
        )

        assertThat(scanned.text).isEqualTo("Clear blurry\nSecond")
        assertThat(scanned.unsure.map { scanned.text.substring(it.first, it.last + 1) }).containsExactly("blurry")
        assertThat(scanned.layout.lines.map { it.text }).containsExactly("Clear blurry", "Second").inOrder()
    }

    @Test
    fun an_edited_line_keeps_the_place_its_line_had_on_the_page_and_the_unsure_marks_go() {
        val scanned = scannedPageOf(
            0,
            595f,
            842f,
            page(listOf(word("Teh", 0.1f, 0.1f, 0.3f)), listOf(word("cat", 0.1f, 0.2f, 0.9f))),
        )

        val edited = scanned.edited("The cat\nsat down\nTail line")

        assertThat(edited.unsure).isEmpty()
        assertThat(edited.layout.lines.map { it.text }).containsExactly("The cat", "sat down", "Tail line").inOrder()
        assertThat(edited.layout.lines[0].top).isEqualTo(scanned.layout.lines[0].top)
        assertThat(edited.layout.lines[1].top).isEqualTo(scanned.layout.lines[1].top)
        assertThat(edited.layout.lines[2].top).isGreaterThan(scanned.layout.lines[1].top)
        assertThat(edited.text).isEqualTo("The cat\nsat down\nTail line")
    }

    @Test
    fun a_word_with_no_usable_box_is_left_out_of_the_text_as_the_layout_leaves_it_out() {
        val blank = OcrWord(text = "gone", corners = emptyList(), confidence = 0.9f)

        val scanned = scannedPageOf(0, 595f, 842f, page(listOf(blank, word("kept", 0.1f, 0.1f, 0.9f))))

        assertThat(scanned.text).isEqualTo("kept")
    }
}
