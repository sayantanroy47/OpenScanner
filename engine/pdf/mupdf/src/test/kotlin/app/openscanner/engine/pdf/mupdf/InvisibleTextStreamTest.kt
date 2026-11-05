// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.structure.OutlineEntry
import app.openscanner.engine.pdf.structure.OutlineLinks
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The invisible text block the editor and the writer share (M3 5.2, FR-OCR-004), and the outline's native layout. */
class InvisibleTextStreamTest {
    private fun word(text: String, left: Float, top: Float, right: Float, bottom: Float) =
        PdfWord(text = text, left = left, top = top, right = right, bottom = bottom)

    @Test
    fun a_block_is_render_mode_three_with_one_run_per_word_in_the_named_font() {
        val stream = InvisibleTextStream.of(
            pageWidthPt = 600f,
            pageHeightPt = 800f,
            words = listOf(word("Hi", 0.1f, 0.1f, 0.2f, 0.12f)),
            font = "OSF1",
        )

        assertThat(stream).startsWith("BT\n3 Tr\n")
        assertThat(stream).endsWith("ET\n")
        assertThat(stream).contains("/OSF1 ")
        // 'H' is 0x48 and 'i' is 0x69, each a four-digit code in the Identity-H string.
        assertThat(stream).contains("<00480069> Tj")
    }

    @Test
    fun a_word_of_only_blanks_draws_nothing_and_no_words_make_an_empty_block() {
        assertThat(InvisibleTextStream.of(600f, 800f, listOf(word("   ", 0.1f, 0.1f, 0.2f, 0.12f)), "OSF1")).isEmpty()
        assertThat(InvisibleTextStream.of(600f, 800f, emptyList(), "OSF1")).isEmpty()
    }

    @Test
    fun the_run_is_placed_from_the_page_size_not_from_the_box_size() {
        val stream = InvisibleTextStream.of(
            pageWidthPt = 600f,
            pageHeightPt = 800f,
            words = listOf(word("A", 0.5f, 0.5f, 0.6f, 0.52f)),
            font = "OSF1",
        )

        // x is 0.5 of 600 points: 300. A box measured in points would put it near 0.5.
        assertThat(stream).contains("1 0 0 1 300.000 ")
    }

    @Test
    fun a_run_is_sized_to_the_box_height_and_scaled_so_its_width_matches_the_box() {
        // A 0.1 x 0.02 box on a 600 x 800 page: 60 points wide, 16 points high, two characters that each advance one em.
        val stream = InvisibleTextStream.of(600f, 800f, listOf(word("Hi", 0.1f, 0.1f, 0.2f, 0.12f)), "OSF1")

        // The font size is the box height: the selection a viewer draws is the word's height.
        assertThat(stream).contains("/OSF1 16.000 Tf")
        // The baseline sits on the bottom of the box, measured up from the bottom of the page: (1 - 0.12) * 800.
        assertThat(stream).contains("1 0 0 1 60.000 704.000 Tm")
        // Two em-wide characters at 16 points are 32 points, so horizontal scaling is 60 / 32 = 187.5 percent.
        assertThat(stream).contains("187.500 Tz")
    }

    @Test
    fun a_combining_mark_does_not_widen_the_run_or_count_towards_its_scale() {
        // "e" followed by a combining acute accent: one advancing character, so the same box needs twice the stretch of "Hi".
        val stream = InvisibleTextStream.of(600f, 800f, listOf(word("é", 0.1f, 0.1f, 0.2f, 0.12f)), "OSF1")

        assertThat(stream).contains("375.000 Tz")
        // Both code units are still written, so the text extracts as the letter with its accent.
        assertThat(stream).contains("<00650301> Tj")
    }

    @Test
    fun the_outline_links_are_laid_out_as_the_native_writer_reads_them() {
        val entries = listOf(
            OutlineEntry("A", 0, 0),
            OutlineEntry("A1", 1, 1),
            OutlineEntry("B", 2, 0),
        )
        val links = OutlineLinks.of(entries)

        val native = nativeOutlineLinks(links, entries.size)

        assertThat(native.size).isEqualTo(6 * 3 + 3)
        assertThat(native.slice(0 until 3)).containsExactly(-1, 0, -1).inOrder()
        assertThat(native[5 * 3 + 0]).isEqualTo(1)
        assertThat(native.takeLast(3)).containsExactly(0, 2, 3).inOrder()
    }

    @Test
    fun an_empty_outline_is_only_the_three_root_values() {
        val native = nativeOutlineLinks(OutlineLinks.of(emptyList()), 0)

        assertThat(native.toList()).containsExactly(-1, -1, 0).inOrder()
    }

    @Test
    fun two_words_on_one_line_are_separated_by_a_space_at_the_first_word_end() {
        val stream = InvisibleTextStream.of(
            pageWidthPt = 600f,
            pageHeightPt = 800f,
            words = listOf(word("Hi", 0.1f, 0.1f, 0.2f, 0.12f), word("there", 0.25f, 0.1f, 0.4f, 0.12f)),
            font = "OSF1",
        )

        // The space is a run of its own, at x = 0.2 of 600 points, drawn unscaled.
        assertThat(stream).contains("1 0 0 1 120.000 704.000 Tm\n100 Tz\n/OSF1 16.000 Tf\n<0020> Tj\n")
        assertThat(stream.split("<0020> Tj").size - 1).isEqualTo(1)
    }

    @Test
    fun words_on_different_lines_get_no_space_between_them() {
        val stream = InvisibleTextStream.of(
            pageWidthPt = 600f,
            pageHeightPt = 800f,
            words = listOf(word("Hi", 0.1f, 0.1f, 0.2f, 0.12f), word("next", 0.1f, 0.2f, 0.25f, 0.22f)),
            font = "OSF1",
        )

        assertThat(stream).doesNotContain("<0020>")
    }

    @Test
    fun the_last_word_of_the_block_gets_no_trailing_space() {
        val stream = InvisibleTextStream.of(600f, 800f, listOf(word("Hi", 0.1f, 0.1f, 0.2f, 0.12f)), "OSF1")

        assertThat(stream).doesNotContain("<0020>")
    }

    @Test
    fun a_word_box_is_not_changed_by_the_space_after_it() {
        val alone = InvisibleTextStream.of(600f, 800f, listOf(word("Hi", 0.1f, 0.1f, 0.2f, 0.12f)), "OSF1")
        val paired = InvisibleTextStream.of(
            600f,
            800f,
            listOf(word("Hi", 0.1f, 0.1f, 0.2f, 0.12f), word("yo", 0.3f, 0.1f, 0.4f, 0.12f)),
            "OSF1",
        )

        // The first word's own run is byte for byte the same whether or not a space follows it.
        assertThat(paired).contains(alone.substringAfter("BT\n3 Tr\n").substringBefore("ET\n"))
    }
}
