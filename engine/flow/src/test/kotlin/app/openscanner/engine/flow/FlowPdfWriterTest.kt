// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import android.graphics.Typeface
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/**
 * Styled text becomes a PDF of the paper the layout asks for (FR-CNV-011): the page count follows the text, a short text is one page, an
 * empty text is one empty page, and the bytes are a PDF.
 *
 * Runs under Robolectric with the native graphics. Not run in this environment; the orchestrator's host lane runs it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FlowPdfWriterTest {
    private val typefaces = FlowTypefaces(regular = Typeface.SANS_SERIF)

    private fun paragraphs(count: Int): String = (1..count).joinToString("\n\n") {
        "Paragraph $it carries enough words to wrap across more than one line of the page, so the layout has real work to do."
    }

    @Test
    fun a_short_text_is_one_page_and_the_bytes_are_a_pdf() {
        val out = ByteArrayOutputStream()

        val pages = FlowPdfWriter(FlowLayout(), typefaces).write("Hello.", out)

        assertThat(pages).isEqualTo(1)
        assertThat(String(out.toByteArray(), Charsets.US_ASCII).take(5)).isEqualTo("%PDF-")
    }

    @Test
    fun a_long_text_runs_onto_more_pages_in_proportion_to_its_length() {
        val short = FlowPdfWriter(FlowLayout(), typefaces).write(paragraphs(5), ByteArrayOutputStream())
        val long = FlowPdfWriter(FlowLayout(), typefaces).write(paragraphs(300), ByteArrayOutputStream())

        assertThat(short).isEqualTo(1)
        assertThat(long).isGreaterThan(short)
    }

    @Test
    fun a_larger_font_needs_more_pages_for_the_same_text() {
        val text = paragraphs(120)
        val small = FlowPdfWriter(FlowLayout(fontSizePt = 9f), typefaces).write(text, ByteArrayOutputStream())
        val large = FlowPdfWriter(FlowLayout(fontSizePt = 15f), typefaces).write(text, ByteArrayOutputStream())

        assertThat(large).isGreaterThan(small)
    }

    @Test
    fun a_shorter_letter_page_never_takes_fewer_pages_than_a_4_for_the_same_text() {
        // US Letter is 792 pt tall against A4's 842 pt, and its text width is a little wider; the height is what breaks pages.
        val text = paragraphs(120)
        val a4 = FlowPdfWriter(FlowLayout(paper = FlowPaper.A4), typefaces).write(text, ByteArrayOutputStream())
        val letter = FlowPdfWriter(FlowLayout(paper = FlowPaper.LETTER), typefaces).write(text, ByteArrayOutputStream())

        assertThat(letter).isAtLeast(a4)
    }

    @Test
    fun an_empty_text_is_one_empty_page_that_is_still_a_pdf() {
        val out = ByteArrayOutputStream()

        val pages = FlowPdfWriter(FlowLayout(), typefaces).write("", out)

        assertThat(pages).isEqualTo(1)
        assertThat(String(out.toByteArray(), Charsets.US_ASCII).take(5)).isEqualTo("%PDF-")
    }

    @Test
    fun the_content_area_is_the_paper_less_the_two_margins() {
        val layout = FlowLayout(paper = FlowPaper.A4, margin = FlowMargin.NORMAL)

        assertThat(layout.contentWidthPt).isEqualTo(595 - 2 * 54)
        assertThat(layout.contentHeightPt).isEqualTo(842 - 2 * 54)
    }

    @Test
    fun a_font_size_outside_the_range_the_app_offers_is_refused() {
        val refused = runCatching { FlowLayout(fontSizePt = 2f) }.exceptionOrNull()

        assertThat(refused).isInstanceOf(IllegalArgumentException::class.java)
    }
}
