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
}
