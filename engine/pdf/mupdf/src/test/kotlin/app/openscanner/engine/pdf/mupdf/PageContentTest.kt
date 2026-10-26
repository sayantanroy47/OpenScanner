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
    fun a_picture_of_another_shape_is_letterboxed_on_named_paper_not_stretched() {
        // A square picture on a 500 x 1000 pt page: 500 x 500, centred vertically.
        val square = PdfPageImage.Jpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), 800, 800, 500f, 1000f, components = 3)
        val out = String(PageContent.of(square, emptyList()), Charsets.US_ASCII)
        assertThat(out).isEqualTo("q\n500.000 0 0 500.000 0.000 250.000 cm\n/Im0 Do\nQ\n")
    }

    @Test
    fun the_text_follows_a_letterboxed_picture() {
        val wide = PdfPageImage.Jpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), 2000, 1000, 500f, 1000f, components = 3)
        val out = String(
            PageContent.of(wide, listOf(PdfWord("ab", left = 0f, top = 0f, right = 0.5f, bottom = 1f))),
            Charsets.US_ASCII,
        )
        // The picture is 500 x 250 at y = 375; a word filling its height is 250 pt high and starts at the picture's bottom.
        assertThat(out).contains("q\n1 0 0 1 0.000 375.000 cm\n")
        assertThat(out).contains("/F1 250.000 Tf\n")
        assertThat(out).endsWith("ET\nQ\n")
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
    fun combining_marks_do_not_widen_the_run() {
        // Four letters and two marks: the run is four ems, so a 0.2 wide box at 0.05 high on a 500 pt page is 100 pt for
        // four ems of 25 pt (0.05 * 1000 / 2 = 25 pt font size): Tz is 100 / (25 * 4) * 100 = 100.
        val out = text(listOf(PdfWord("नमस्ते", 0.1f, 0.1f, 0.3f, 0.15f)))

        assertThat(out).contains("/F1 50.000 Tf")
        // widthPt 100, heightPt 50: 100 / (50 * 4) * 100 = 50.
        assertThat(out).contains("50.000 Tz")
    }

    @Test
    fun a_run_of_only_marks_is_not_drawn() {
        assertThat(text(listOf(PdfWord("́́", 0.1f, 0.1f, 0.3f, 0.15f)))).doesNotContain("BT")
    }

    @Test
    fun the_font_says_which_codes_advance_nothing() {
        val ranges = GlyphlessFont.zeroWidthRanges
        fun zero(code: Int) = (0 until ranges.size / 2).any { code in ranges[2 * it]..ranges[2 * it + 1] }

        assertThat(ranges.size % 2).isEqualTo(0)
        assertThat(zero(0x0301)).isTrue() // combining acute
        assertThat(zero(0x094D)).isTrue() // virama
        assertThat(zero(0xDC00)).isTrue() // a low surrogate
        assertThat(zero('a'.code)).isFalse()
        assertThat(zero(0x0928)).isFalse() // a Devanagari letter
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
