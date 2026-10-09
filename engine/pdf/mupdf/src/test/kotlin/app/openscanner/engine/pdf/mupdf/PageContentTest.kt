// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageContentTest {
    private val page = PdfPageImage.Jpeg(
        bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte()),
        widthPx = 1000,
        heightPx = 2000,
        widthPt = 500f,
        heightPt = 1000f,
        components = 3,
    )

    private fun text(words: List<PdfWord>) = String(PageContent.of(page, words), Charsets.US_ASCII)

    @Test
    fun the_picture_is_stretched_over_the_whole_page() {
        assertThat(text(emptyList())).isEqualTo("q\n500.000 0 0 1000.000 0 0 cm\n/Im0 Do\nQ\n")
    }

    @Test
    fun a_word_is_invisible_text_placed_at_the_bottom_left_of_its_box() {
        val out = text(listOf(PdfWord("ab", left = 0.1f, top = 0.2f, right = 0.3f, bottom = 0.3f)))

        assertThat(out).contains("BT\n3 Tr\n")
        // x = 0.1 * 500; y = (1 - 0.3) * 1000: the PDF origin is the bottom-left, the boxes count from the top.
        assertThat(out).contains("1 0 0 1 50.000 700.000 Tm\n")
        // The font size is the box height, 0.1 * 1000.
        assertThat(out).contains("/F1 100.000 Tf\n")
        // Two characters of one em each is 200 pt wide at this size; the box is 100 pt wide, so Tz is 50.
        assertThat(out).contains("50.000 Tz\n")
        assertThat(out).contains("<00610062> Tj\n")
        assertThat(out).endsWith("ET\n")
    }

    @Test
    fun any_script_is_two_bytes_per_code_unit() {
        val out = text(listOf(PdfWord("日本Я", 0.1f, 0.1f, 0.4f, 0.15f)))

        assertThat(out).contains("<65E5672C042F> Tj")
    }

    @Test
    fun a_right_to_left_word_is_stored_in_the_order_it_is_drawn() {
        // Logical order is m-r-h-b-a; drawn left to right it is a-b-h-r-m, which is what the stream holds.
        assertThat(PageContent.visualOrder("مرحبا")).isEqualTo("ابحرم")
        assertThat(PageContent.visualOrder("Invoice")).isEqualTo("Invoice")
        assertThat(PageContent.visualOrder("مرحبا")).hasLength(5)
    }

    @Test
    fun a_combining_mark_stays_after_its_letter() {
        // Hebrew shalom with a point (a non-spacing mark) under the first letter: the pair moves as one.
        val word = "שׁלום"
        assertThat(PageContent.visualOrder(word)).isEqualTo("םולשׁ")
    }

    @Test
    fun blank_words_are_not_drawn() {
        assertThat(text(listOf(PdfWord("  ", 0.1f, 0.1f, 0.4f, 0.15f)))).doesNotContain("BT")
    }

    @Test
    fun the_scale_is_kept_inside_what_a_viewer_will_accept() {
        val out = text(listOf(PdfWord("i", 0.0f, 0.0f, 1.0f, 0.001f)))

        assertThat(out).contains("10000.000 Tz")
    }

    @Test
    fun the_same_input_is_the_same_bytes() {
        val words = listOf(PdfWord("a", 0.1f, 0.1f, 0.2f, 0.2f), PdfWord("b", 0.3f, 0.1f, 0.4f, 0.2f))

        assertThat(PageContent.of(page, words)).isEqualTo(PageContent.of(page, words))
    }
}
