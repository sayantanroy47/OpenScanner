// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.structure

import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A page's own characters as layout lines (M3 5.2): words, lines, and segments at wide spaces. */
class PdfLayoutInputTest {
    private val size = PdfSize(width = 600f, height = 800f)

    /** One character with its box in points. A newline mark has no box. */
    private data class Glyph(
        val codePoint: Int,
        val left: Float,
        val right: Float,
        val top: Float = 100f,
        val bottom: Float = 112f,
        val bold: Boolean = false,
    )

    /** The characters of [text] at [advance] points each, starting at [left] on the line from [top] to [bottom]. */
    private fun run(text: String, left: Float, top: Float = 100f, bottom: Float = 112f, advance: Float = 5f): List<Glyph> =
        text.codePoints().toArray().mapIndexed { i, cp ->
            Glyph(cp, left + i * advance, left + (i + 1) * advance, top, bottom)
        }

    private fun newline() = Glyph(PdfPageText.NEWLINE, 0f, 0f, 0f, 0f)

    private fun build(chars: List<Glyph>, images: List<PdfRect> = emptyList()): PdfPageText {
        val codePoints = IntArray(chars.size) { chars[it].codePoint }
        val boxes = FloatArray(chars.size * 4)
        chars.forEachIndexed { i, c ->
            boxes[4 * i] = c.left
            boxes[4 * i + 1] = c.top
            boxes[4 * i + 2] = c.right
            boxes[4 * i + 3] = c.bottom
        }
        return PdfPageText(codePoints, boxes, images, BooleanArray(chars.size) { chars[it].bold })
    }

    @Test
    fun a_line_of_words_is_one_layout_line_with_its_words_joined() {
        val lines = build(run("Hello world", left = 10f)).toLayoutPage(size).lines

        assertThat(lines).hasSize(1)
        assertThat(lines.single().text).isEqualTo("Hello world")
    }

    @Test
    fun a_newline_mark_ends_a_line() {
        val page = build(run("First", 10f) + newline() + run("Second", 10f, top = 120f, bottom = 132f))

        val text = page.toLayoutPage(size).lines.map { it.text }

        assertThat(text).containsExactly("First", "Second").inOrder()
    }

    @Test
    fun a_wide_space_splits_a_line_into_segments_and_a_narrow_one_does_not() {
        val wide = listOf(Glyph('A'.code, 10f, 15f), Glyph(' '.code, 15f, 200f), Glyph('B'.code, 200f, 205f))

        val wideLine = build(wide).toLayoutPage(size).lines.single()
        val narrowLine = build(run("Hello world", 10f)).toLayoutPage(size).lines.single()

        assertThat(wideLine.segments.map { it.text }).containsExactly("A", "B").inOrder()
        assertThat(narrowLine.segments).hasSize(1)
    }

    @Test
    fun boxes_are_page_fractions_so_they_match_the_ocr_contract() {
        val line = build(run("Hi", left = 60f, top = 80f, bottom = 92f)).toLayoutPage(size).lines.single()

        assertThat(line.left).isWithin(1e-5f).of(60f / 600f)
        assertThat(line.right).isWithin(1e-5f).of(70f / 600f)
        assertThat(line.top).isWithin(1e-5f).of(80f / 800f)
        assertThat(line.bottom).isWithin(1e-5f).of(92f / 800f)
    }

    @Test
    fun an_empty_text_layer_or_a_zero_size_page_has_no_lines() {
        assertThat(PdfPageText.EMPTY.toLayoutPage(size).lines).isEmpty()
        assertThat(build(run("text", 10f)).toLayoutPage(PdfSize(0f, 800f)).lines).isEmpty()
    }

    @Test
    fun a_character_with_no_box_ends_the_word_it_was_in() {
        val chars = run("ab", 10f) + Glyph('c'.code, 0f, 0f, 0f, 0f) + run("de", 40f)

        val line = build(chars).toLayoutPage(size).lines.single()

        assertThat(line.text).isEqualTo("ab de")
    }

    @Test
    fun a_line_set_mostly_in_bold_is_a_bold_line_and_a_regular_one_is_not() {
        val bold = run("Heading", 10f).map { it.copy(bold = true) }
        val regular = run("text", 10f, top = 130f, bottom = 142f)

        val lines = build(bold + newline() + regular).toLayoutPage(size).lines

        assertThat(lines.map { it.bold }).containsExactly(true, false).inOrder()
    }

    @Test
    fun a_line_with_only_a_few_bold_characters_is_not_bold() {
        val mixed = run("Plain words here", 10f).mapIndexed { i, g -> if (i < 2) g.copy(bold = true) else g }

        assertThat(build(mixed).toLayoutPage(size).lines.single().bold).isFalse()
    }

    @Test
    fun the_pictures_of_a_page_become_figure_boxes_as_page_fractions() {
        val picture = PdfRect(left = 60f, top = 80f, right = 360f, bottom = 240f)
        val page = build(run("text", 10f), images = listOf(picture))

        val figures = page.toLayoutPage(size).figures

        assertThat(figures).hasSize(1)
        assertThat(figures.single().left).isWithin(1e-5f).of(60f / 600f)
        assertThat(figures.single().bottom).isWithin(1e-5f).of(240f / 800f)
    }

    @Test
    fun a_page_with_no_text_still_reports_its_pictures() {
        val picture = PdfRect(left = 0f, top = 0f, right = 100f, bottom = 100f)

        val page = PdfPageText(IntArray(0), FloatArray(0), listOf(picture)).toLayoutPage(size)

        assertThat(page.lines).isEmpty()
        assertThat(page.figures).hasSize(1)
    }
}
