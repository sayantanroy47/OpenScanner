// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer.reflow

import app.openscanner.engine.pdf.viewer.PdfPageText
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfReflowTest {
    /** One line of a fixture page: its text, and the box it covers in points. Characters share the width evenly. */
    private data class Spec(val text: String, val left: Float, val top: Float, val width: Float, val height: Float = 12f)

    private fun pageOf(vararg lines: Spec): PdfPageText {
        val codes = ArrayList<Int>()
        val boxes = ArrayList<Float>()
        for (line in lines) {
            val chars = line.text.codePoints().toArray()
            val step = line.width / chars.size
            chars.forEachIndexed { column, cp ->
                codes += cp
                boxes += listOf(line.left + column * step, line.top, line.left + (column + 1) * step, line.top + line.height)
            }
            codes += PdfPageText.NEWLINE
            boxes += listOf(0f, 0f, 0f, 0f)
        }
        return PdfPageText(codes.toIntArray(), boxes.toFloatArray())
    }

    private fun reflow(vararg lines: Spec): List<ReflowBlock> = PdfReflow.build(page = 0, text = pageOf(*lines))

    @Test
    fun an_empty_page_has_no_blocks() {
        assertThat(PdfReflow.build(0, PdfPageText.EMPTY)).isEmpty()
    }

    @Test
    fun lines_close_together_form_one_paragraph() {
        val blocks = reflow(
            Spec("The quick brown fox", 50f, 100f, 300f),
            Spec("jumps over the dog.", 50f, 114f, 300f),
        )

        assertThat(blocks).hasSize(1)
        assertThat(blocks[0].kind).isEqualTo(ReflowKind.BODY)
        assertThat(blocks[0].text).isEqualTo("The quick brown fox jumps over the dog.")
    }

    @Test
    fun a_large_gap_starts_a_new_paragraph() {
        val blocks = reflow(
            Spec("First paragraph ends here.", 50f, 100f, 300f),
            Spec("Second paragraph starts after a gap.", 50f, 170f, 300f),
        )

        assertThat(blocks.map { it.text }).containsExactly(
            "First paragraph ends here.",
            "Second paragraph starts after a gap.",
        ).inOrder()
    }

    @Test
    fun a_word_broken_at_a_line_end_is_joined_without_the_hyphen() {
        val blocks = reflow(
            Spec("This is an exam-", 50f, 100f, 300f),
            Spec("ple of a broken word.", 50f, 114f, 300f),
        )

        assertThat(blocks.single().text).isEqualTo("This is an example of a broken word.")
    }

    @Test
    fun a_hyphen_before_a_capital_is_kept_as_it_is() {
        val blocks = reflow(
            Spec("Written in the year 2026-", 50f, 100f, 300f),
            Spec("Paris was quiet.", 50f, 114f, 300f),
        )

        assertThat(blocks.single().text).isEqualTo("Written in the year 2026- Paris was quiet.")
    }

    @Test
    fun a_short_tall_line_is_a_heading_and_a_taller_one_is_level_one() {
        val blocks = reflow(
            Spec("Chapter One", 50f, 60f, 150f, height = 20f),
            Spec("Body text follows the heading and is set at the usual size.", 50f, 90f, 300f),
            Spec("It continues on a second line of the same paragraph.", 50f, 104f, 300f),
            Spec("And on a third, so the body size is the common one.", 50f, 118f, 300f),
        )

        assertThat(blocks[0].kind).isEqualTo(ReflowKind.HEADING)
        assertThat(blocks[0].level).isEqualTo(1)
        assertThat(blocks[1].kind).isEqualTo(ReflowKind.BODY)
        assertThat(blocks[1].level).isEqualTo(0)
        assertThat(blocks[1].text).startsWith("Body text follows")
    }

    @Test
    fun a_slightly_taller_short_line_is_a_level_two_heading() {
        val blocks = reflow(
            Spec("Section", 50f, 60f, 80f, height = 16f),
            Spec("Body line one.", 50f, 90f, 300f),
            Spec("Body line two.", 50f, 104f, 300f),
            Spec("Body line three.", 50f, 118f, 300f),
        )

        assertThat(blocks[0].kind).isEqualTo(ReflowKind.HEADING)
        assertThat(blocks[0].level).isEqualTo(2)
    }

    @Test
    fun two_columns_are_read_down_the_left_then_the_right() {
        val blocks = reflow(
            Spec("Left one", 50f, 0f, 200f),
            Spec("Right one", 300f, 0f, 200f),
            Spec("Left two", 50f, 14f, 200f),
            Spec("Right two", 300f, 14f, 200f),
            Spec("Left three", 50f, 28f, 200f),
            Spec("Right three", 300f, 28f, 200f),
            Spec("Left four", 50f, 42f, 200f),
            Spec("Right four", 300f, 42f, 200f),
        )

        assertThat(blocks.map { it.text }).containsExactly(
            "Left one Left two Left three Left four",
            "Right one Right two Right three Right four",
        ).inOrder()
    }

    @Test
    fun a_line_across_both_columns_keeps_its_place_between_them() {
        val blocks = reflow(
            Spec("Left one", 50f, 0f, 200f),
            Spec("Right one", 300f, 0f, 200f),
            Spec("Across the page", 50f, 20f, 450f, height = 16f),
            Spec("Left three", 50f, 40f, 200f),
            Spec("Right three", 300f, 40f, 200f),
            Spec("Left four", 50f, 56f, 200f),
            Spec("Right four", 300f, 56f, 200f),
            Spec("Left five", 50f, 72f, 200f),
            Spec("Right five", 300f, 72f, 200f),
        )

        val heading = blocks.indexOfFirst { it.kind == ReflowKind.HEADING }
        assertThat(heading).isEqualTo(2)
        assertThat(blocks[heading].text).isEqualTo("Across the page")
        assertThat(blocks[heading + 1].text).startsWith("Left three")
    }

    @Test
    fun a_page_with_few_narrow_lines_is_not_read_as_two_columns() {
        val lines = PdfReflow.lines(pageOf(Spec("Only", 50f, 0f, 100f), Spec("Two", 300f, 0f, 100f)))

        assertThat(PdfReflow.gutterOf(lines, 50f, 400f)).isNull()
        // Each line is indented past the one before and the one before is short, so each starts its own paragraph.
        val blocks = reflow(Spec("Only", 50f, 0f, 100f), Spec("Two", 300f, 0f, 100f))
        assertThat(blocks.map { it.text }).containsExactly("Only", "Two").inOrder()
    }

    @Test
    fun runs_of_spaces_collapse_to_one_and_lines_are_trimmed() {
        val blocks = reflow(Spec("  a    b  ", 50f, 100f, 300f))

        assertThat(blocks.single().text).isEqualTo("a b")
    }

    @Test
    fun every_character_keeps_the_index_of_the_page_character_it_came_from() {
        val blocks = reflow(Spec("abc", 50f, 100f, 30f))

        val block = blocks.single()
        assertThat(block.sources).asList().containsExactly(0, 1, 2).inOrder()
    }

    @Test
    fun a_joined_line_break_has_no_source() {
        val blocks = reflow(
            Spec("ab", 50f, 100f, 20f),
            Spec("cd", 50f, 114f, 20f),
        )

        val block = blocks.single()
        assertThat(block.text).isEqualTo("ab cd")
        assertThat(block.sources[2]).isEqualTo(PdfReflow.NO_SOURCE)
    }

    @Test
    fun a_block_has_one_source_per_character() {
        val blocks = reflow(Spec("héllo", 50f, 100f, 50f))

        assertThat(blocks.single().sources.size).isEqualTo(blocks.single().text.length)
    }

    @Test
    fun the_headings_of_a_reflow_are_listed_with_their_block_index() {
        val blocks = reflow(
            Spec("Title", 50f, 40f, 80f, height = 20f),
            Spec("Some body text here.", 50f, 80f, 300f),
            Spec("More body text.", 50f, 94f, 300f),
            Spec("Last body line.", 50f, 108f, 300f),
            Spec("Subtitle", 50f, 130f, 120f, height = 16f),
        )

        val headings = blocks.headings()

        assertThat(headings.map { it.title }).containsExactly("Title", "Subtitle").inOrder()
        assertThat(headings.map { it.block }).containsExactly(0, 2).inOrder()
    }
}
