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
 * Runs under Robolectric with the native graphics. Robolectric has no native PDF library, so [ShadowPdfDocument] stands in for the platform's
 * `PdfDocument`: the pages and the page count are the layout's, and the file is a PDF that names each page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O], shadows = [ShadowPdfDocument::class])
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
    fun an_outline_entry_is_on_the_page_its_text_starts_on_and_a_later_chapter_is_on_a_later_page() {
        val first = paragraphs(120)
        val second = "CHAPTER TWO STARTS HERE"
        val text = "$first\n\n$second\n\n${paragraphs(3)}"
        val marks = listOf(
            FlowMark("One", offset = 0, depth = 0),
            FlowMark("Two", offset = text.indexOf(second), depth = 0),
        )

        val written = FlowPdfWriter(FlowLayout(), typefaces).writeWithMarks(text, ByteArrayOutputStream(), marks)

        assertThat(written.pageCount).isGreaterThan(1)
        assertThat(written.marks.map { it.title }).containsExactly("One", "Two").inOrder()
        assertThat(written.marks[0].pageIndex).isEqualTo(0)
        assertThat(written.marks[1].pageIndex).isGreaterThan(0)
        assertThat(written.marks[1].pageIndex).isLessThan(written.pageCount)
    }

    @Test
    fun a_chapter_at_the_end_of_a_long_text_is_on_the_last_page() {
        val text = "${paragraphs(200)}\n\nLAST CHAPTER"
        val marks = listOf(FlowMark("Last", offset = text.indexOf("LAST CHAPTER"), depth = 0))

        val written = FlowPdfWriter(FlowLayout(), typefaces).writeWithMarks(text, ByteArrayOutputStream(), marks)

        assertThat(written.marks.single().pageIndex).isEqualTo(written.pageCount - 1)
    }

    @Test
    fun empty_chapters_sit_on_the_page_of_the_text_that_follows_them() {
        val text = "Only chapter.\n\n\n\nAfter the empty ones."
        val afterEmpty = text.indexOf("After")
        val marks = listOf(
            FlowMark("A", offset = 0, depth = 0),
            FlowMark("Empty", offset = afterEmpty, depth = 0),
            FlowMark("Empty too", offset = afterEmpty, depth = 0),
        )

        val written = FlowPdfWriter(FlowLayout(), typefaces).writeWithMarks(text, ByteArrayOutputStream(), marks)

        assertThat(written.pageCount).isEqualTo(1)
        assertThat(written.marks.map { it.pageIndex }).containsExactly(0, 0, 0).inOrder()
        assertThat(written.marks.map { it.title }).containsExactly("A", "Empty", "Empty too").inOrder()
    }

    @Test
    fun nested_levels_come_back_as_they_were_given_and_no_marks_leaves_the_page_count_as_write_makes_it() {
        val text = paragraphs(10)
        val marks = listOf(FlowMark("Part", 0, 0), FlowMark("Chapter", text.indexOf("Paragraph 5"), 1))

        val withMarks = FlowPdfWriter(FlowLayout(), typefaces).writeWithMarks(text, ByteArrayOutputStream(), marks)
        val without = FlowPdfWriter(FlowLayout(), typefaces).writeWithMarks(text, ByteArrayOutputStream(), emptyList())

        assertThat(withMarks.marks.map { it.depth }).containsExactly(0, 1).inOrder()
        assertThat(without.marks).isEmpty()
        assertThat(without.pageCount).isEqualTo(withMarks.pageCount)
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
    fun the_caller_is_told_each_page_in_order_with_the_total() {
        val told = mutableListOf<Pair<Int, Int>>()

        val written = FlowPdfWriter(FlowLayout(), typefaces)
            .writeWithMarks(paragraphs(300), ByteArrayOutputStream(), emptyList(), onPage = { done, total -> told += done to total })

        assertThat(told.map { it.first }).containsExactlyElementsIn((1..written.pageCount).toList()).inOrder()
        assertThat(told.map { it.second }.toSet()).containsExactly(written.pageCount)
    }

    @Test
    fun a_cancelled_check_stops_the_drawing_before_the_next_page_and_writes_nothing() {
        val out = ByteArrayOutputStream()
        val stop = IllegalStateException("cancelled")
        var pagesChecked = 0

        val thrown = runCatching {
            FlowPdfWriter(FlowLayout(), typefaces).writeWithMarks(
                paragraphs(300),
                out,
                emptyList(),
                checkCancelled = { if (++pagesChecked > 2) throw stop },
            )
        }.exceptionOrNull()

        // Without the check the loop ran to the last page, and a cancelled book still took the whole time (R04a-011).
        assertThat(thrown).isSameInstanceAs(stop)
        assertThat(pagesChecked).isEqualTo(3)
        assertThat(out.size()).isEqualTo(0)
    }

    @Test
    fun a_font_size_outside_the_range_the_app_offers_is_refused() {
        val refused = runCatching { FlowLayout(fontSizePt = 2f) }.exceptionOrNull()

        assertThat(refused).isInstanceOf(IllegalArgumentException::class.java)
    }
}
