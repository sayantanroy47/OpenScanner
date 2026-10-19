// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr

import app.openscanner.core.model.Point
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OcrTextOpsTest {
    private fun word(text: String, x0: Float, y0: Float, x1: Float, y1: Float, line: Int, block: Int) = OcrWord(
        text, listOf(Point(x0, y0), Point(x1, y0), Point(x1, y1), Point(x0, y1)), 0.9f, line, block,
    )

    private fun line(block: Int, @Suppress("UNUSED_PARAMETER") index: Int, vararg words: OcrWord) =
        OcrLine(words.toList(), block)

    /** Two blocks: a two-line paragraph, then a one-line one. */
    private val page = OcrPageResult(
        pageId = "p",
        languageTag = "en",
        engine = "test",
        engineVersion = "1",
        lines = listOf(
            line(0, 0, word("Hello", 0.1f, 0.1f, 0.2f, 0.12f, 0, 0), word("world", 0.22f, 0.1f, 0.32f, 0.12f, 0, 0)),
            line(0, 1, word("second", 0.1f, 0.13f, 0.22f, 0.15f, 1, 0), word("line", 0.24f, 0.13f, 0.3f, 0.15f, 1, 0)),
            line(1, 2, word("Another", 0.1f, 0.3f, 0.25f, 0.32f, 2, 1), word("block", 0.27f, 0.3f, 0.37f, 0.32f, 2, 1)),
        ),
    )

    // ---- selection

    @Test
    fun dragging_the_end_handle_takes_every_word_up_to_where_it_is_let_go() {
        val word = OcrSelection.press(page, null, 0.27f, 0.11f)!!

        val dragged = OcrSelection.drag(page, word, OcrSelection.End.END, 0.26f, 0.14f)!!

        assertThat(dragged.level).isEqualTo(OcrSelection.Level.RANGE)
        assertThat(OcrSelection.textOf(page, dragged)).isEqualTo("world\nsecond line")
    }

    @Test
    fun dragging_the_start_past_the_end_swaps_them_and_nothing_near_keeps_the_selection() {
        val word = OcrSelection.press(page, null, 0.15f, 0.14f)!!

        val dragged = OcrSelection.drag(page, word, OcrSelection.End.START, 0.3f, 0.31f)!!

        assertThat(OcrSelection.textOf(page, dragged)).isEqualTo("second line\n\nAnother block")
        assertThat(OcrSelection.drag(page, word, OcrSelection.End.END, 0.9f, 0.9f)).isEqualTo(word)
    }

    @Test
    fun a_press_on_a_word_selects_that_word() {
        val selection = OcrSelection.press(page, null, 0.27f, 0.11f)!!

        assertThat(selection.level).isEqualTo(OcrSelection.Level.WORD)
        assertThat(OcrSelection.textOf(page, selection)).isEqualTo("world")
    }

    @Test
    fun pressing_again_widens_to_the_line_then_the_block_then_the_page() {
        var selection = OcrSelection.press(page, null, 0.27f, 0.11f)!!
        selection = OcrSelection.press(page, selection, 0.27f, 0.11f)!!
        assertThat(OcrSelection.textOf(page, selection)).isEqualTo("Hello world")

        selection = OcrSelection.press(page, selection, 0.27f, 0.11f)!!
        assertThat(selection.level).isEqualTo(OcrSelection.Level.BLOCK)
        assertThat(OcrSelection.textOf(page, selection)).isEqualTo("Hello world\nsecond line")

        selection = OcrSelection.press(page, selection, 0.27f, 0.11f)!!
        assertThat(selection.level).isEqualTo(OcrSelection.Level.PAGE)
        assertThat(OcrSelection.textOf(page, selection)).isEqualTo("Hello world\nsecond line\n\nAnother block")
    }

    @Test
    fun a_press_somewhere_else_starts_again_at_a_word() {
        var selection = OcrSelection.press(page, null, 0.27f, 0.11f)!!
        selection = OcrSelection.press(page, selection, 0.27f, 0.11f)!!

        selection = OcrSelection.press(page, selection, 0.3f, 0.31f)!!

        assertThat(selection.level).isEqualTo(OcrSelection.Level.WORD)
        assertThat(OcrSelection.textOf(page, selection)).isEqualTo("block")
    }

    @Test
    fun a_press_on_empty_paper_selects_nothing() {
        assertThat(OcrSelection.press(page, null, 0.8f, 0.8f)).isNull()
    }

    @Test
    fun a_press_just_off_a_word_still_finds_it() {
        val selection = OcrSelection.press(page, null, 0.205f, 0.115f)

        assertThat(OcrSelection.textOf(page, selection!!)).isEqualTo("Hello")
    }

    @Test
    fun the_whole_page_is_all_its_words_in_reading_order() {
        assertThat(OcrSelection.textOf(page, OcrSelection.all(page)))
            .isEqualTo("Hello world\nsecond line\n\nAnother block")
    }

    // ---- editing

    @Test
    fun a_fixed_word_keeps_every_line_where_it_was() {
        val edited = OcrEdit.apply(page, "Hello there\nsecond line\n\nAnother block")

        assertThat(edited.userEdited).isTrue()
        assertThat(edited.lines.map { it.text })
            .containsExactly("Hello there", "second line", "Another block")
            .inOrder()
        edited.lines.forEach { line -> assertThat(line.words.all { it.hasUsableBox }).isTrue() }
        // The line still sits where the line sat.
        assertThat(edited.lines[0].bounds!![0]).isWithin(1e-4f).of(0.1f)
        assertThat(edited.lines[0].bounds!![2]).isWithin(1e-4f).of(0.32f)
        assertThat(edited.lines[2].blockIndex).isEqualTo(1)
    }

    @Test
    fun the_edited_text_reads_back_as_what_was_typed() {
        val typed = "Hello there\nsecond line\n\nAnother block"

        assertThat(OcrText.of(OcrEdit.apply(page, typed))).isEqualTo(typed)
    }

    @Test
    fun words_are_laid_along_the_line_left_to_right_in_proportion_to_their_length() {
        val edited = OcrEdit.apply(page, "A much longer opening\nsecond line\n\nAnother block")
        val words = edited.lines[0].words

        assertThat(words.map { it.bounds[0] }).isInStrictOrder()
        assertThat(words.map { it.text }).containsExactly("A", "much", "longer", "opening").inOrder()
        val widths = words.map { it.bounds[2] - it.bounds[0] }
        assertThat(widths.last()).isGreaterThan(widths.first())
    }

    @Test
    fun a_line_typed_in_between_has_no_box_and_the_lines_around_it_keep_theirs() {
        val edited = OcrEdit.apply(page, "Hello world\na line I added\nsecond line\n\nAnother blok")

        assertThat(edited.lines.map { it.text }).containsExactly(
            "Hello world", "a line I added", "second line", "Another blok",
        ).inOrder()
        assertThat(edited.lines.map { line -> line.words.all { it.hasUsableBox } })
            .containsExactly(true, false, true, true).inOrder()
        // A corrected typo is still the same line: it keeps the box of "Another block".
        assertThat(edited.lines[3].bounds!![1]).isWithin(1e-4f).of(0.3f)
    }

    @Test
    fun an_edit_that_changes_the_line_count_keeps_the_text_without_boxes() {
        val edited = OcrEdit.apply(page, "One\nTwo\nThree\nFour\n\nFive")

        assertThat(edited.lines.map { it.text }).containsExactly("One", "Two", "Three", "Four", "Five").inOrder()
        assertThat(edited.words.none { it.hasUsableBox }).isTrue()
        assertThat(OcrSelection.press(edited, null, 0.1f, 0.1f)).isNull()
    }

    @Test
    fun clearing_all_the_text_leaves_an_empty_edited_page() {
        val edited = OcrEdit.apply(page, "  \n ")

        assertThat(edited.isEmpty).isTrue()
        assertThat(edited.userEdited).isTrue()
    }

    // ---- one word

    @Test
    fun a_word_can_be_replaced_where_it_stands_and_becomes_a_persons_own() {
        val fixed = OcrEdit.replaceWord(page, OcrSelection.WordRef(1, 0), "SECOND")

        assertThat(fixed.lines[1].words[0].text).isEqualTo("SECOND")
        assertThat(fixed.lines[1].words[0].confidence).isEqualTo(1f)
        assertThat(fixed.lines[1].words[0].corners).isEqualTo(page.lines[1].words[0].corners)
        assertThat(fixed.userEdited).isTrue()
        // Nothing else moved.
        assertThat(fixed.lines[0]).isEqualTo(page.lines[0])
        assertThat(fixed.lines[2]).isEqualTo(page.lines[2])
        assertThat(fixed.lines[1].words[1]).isEqualTo(page.lines[1].words[1])
    }

    @Test
    fun a_replacement_with_a_space_splits_the_word_across_its_box_and_two_words_can_be_joined() {
        val split = OcrEdit.replaceWord(page, OcrSelection.WordRef(0, 0), "Hel lo")

        assertThat(split.lines[0].words.map { it.text }).containsExactly("Hel", "lo", "world").inOrder()
        assertThat(split.lines[0].words[0].bounds[0]).isWithin(1e-4f).of(0.1f)
        assertThat(split.lines[0].words[1].bounds[2]).isWithin(1e-4f).of(0.2f)

        val joined = OcrEdit.joinWithNext(split, OcrSelection.WordRef(0, 0))

        assertThat(joined.lines[0].words.map { it.text }).containsExactly("Hello", "world").inOrder()
        assertThat(joined.lines[0].words[0].bounds[2]).isWithin(1e-4f).of(0.2f)
        assertThat(OcrEdit.joinWithNext(page, OcrSelection.WordRef(0, 1))).isEqualTo(page)
    }

    @Test
    fun an_empty_replacement_or_a_word_that_is_not_there_changes_nothing() {
        assertThat(OcrEdit.replaceWord(page, OcrSelection.WordRef(0, 0), "  ")).isEqualTo(page)
        assertThat(OcrEdit.replaceWord(page, OcrSelection.WordRef(9, 0), "x")).isEqualTo(page)
        assertThat(OcrEdit.replaceWord(page, OcrSelection.WordRef(0, 9), "x")).isEqualTo(page)
    }
}
