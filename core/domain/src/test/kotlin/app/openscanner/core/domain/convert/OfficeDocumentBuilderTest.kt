// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.engine.office.OfficePicture
import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.LayoutBox
import app.openscanner.engine.ocr.layout.LayoutLine
import app.openscanner.engine.ocr.layout.LayoutPage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The office document a set of pages becomes (M5 5.3): the pages, their layout, their figures and the document's own facts. */
class OfficeDocumentBuilderTest {
    /** A fake cropper: it records each box it was asked for and returns a picture of the box's size in pixels, or nothing. */
    private class RecordingCropper(private val answer: Boolean = true) : FigureCropper {
        val boxes = ArrayList<LayoutBox>()

        override fun crop(jpeg: ByteArray, box: LayoutBox): OfficePicture? {
            boxes += box
            if (!answer) return null
            return OfficePicture(byteArrayOf(1, 2, 3), 4, 2)
        }
    }

    private fun line(text: String, top: Float, height: Float = 0.015f, left: Float = 0.1f, right: Float = 0.6f) =
        LayoutLine(text = text, left = left, top = top, right = right, bottom = top + height)

    private fun source(
        lines: List<LayoutLine>,
        figures: List<LayoutBox> = emptyList(),
        widthPt: Float = 595f,
        heightPt: Float = 842f,
        picture: suspend () -> ByteArray? = { byteArrayOf(9) },
    ) = OfficeSourcePage(LayoutPage(lines, figures), widthPt, heightPt, picture)

    private fun builder(cropper: FigureCropper) = OfficeDocumentBuilder(cropper)

    @Test
    fun the_document_keeps_its_title_creation_instant_language_and_tags() = runTest {
        val document = builder(RecordingCropper()).build(
            title = "Receipt",
            created = "2026-10-17T10:00:00Z",
            language = "de",
            tags = listOf("money"),
            pages = listOf(source(listOf(line("Total 9.00", 0.1f)))),
        )
        assertThat(document.title).isEqualTo("Receipt")
        assertThat(document.created).isEqualTo("2026-10-17T10:00:00Z")
        assertThat(document.language).isEqualTo("de")
        assertThat(document.tags).containsExactly("money")
    }

    @Test
    fun there_is_one_office_page_per_source_page_in_order_with_its_size() = runTest {
        val document = builder(RecordingCropper()).build(
            title = "Two",
            created = "2026-10-17T10:00:00Z",
            language = "und",
            tags = emptyList(),
            pages = listOf(
                source(listOf(line("first", 0.1f)), widthPt = 595f, heightPt = 842f),
                source(listOf(line("second", 0.1f)), widthPt = 842f, heightPt = 595f),
            ),
        )
        assertThat(document.pages.map { it.index }).containsExactly(0, 1).inOrder()
        assertThat(document.pages[0].widthPt).isEqualTo(595f)
        assertThat(document.pages[1].widthPt).isEqualTo(842f)
        assertThat(document.pages[1].heightPt).isEqualTo(595f)
    }

    @Test
    fun a_page_with_no_text_is_kept_so_the_page_numbers_still_match() = runTest {
        val document = builder(RecordingCropper()).build(
            title = "Gap",
            created = "2026-10-17T10:00:00Z",
            language = "und",
            tags = emptyList(),
            pages = listOf(source(listOf(line("before", 0.1f))), source(emptyList()), source(listOf(line("after", 0.1f)))),
        )
        assertThat(document.pages).hasSize(3)
        assertThat(document.pages[1].layout.lines).isEmpty()
        assertThat(document.pages[2].layout.lines.map { it.text }).containsExactly("after")
    }

    @Test
    fun a_heading_set_larger_than_the_body_is_read_as_a_heading() = runTest {
        val document = builder(RecordingCropper()).build(
            title = "Headed",
            created = "2026-10-17T10:00:00Z",
            language = "und",
            tags = emptyList(),
            pages = listOf(
                source(
                    listOf(
                        line("Chapter one", 0.1f, height = 0.03f),
                        line("body line one", 0.15f),
                        line("body line two", 0.17f),
                        line("body line three", 0.19f),
                    ),
                ),
            ),
        )
        assertThat(document.pages.single().layout.headings.map { it.text }).containsExactly("Chapter one")
    }

    @Test
    fun a_figure_box_is_cut_from_the_page_picture_and_kept_under_its_block() = runTest {
        val cropper = RecordingCropper()
        val box = LayoutBox(0.1f, 0.5f, 0.5f, 0.7f)
        val document = builder(cropper).build(
            title = "Figure",
            created = "2026-10-17T10:00:00Z",
            language = "und",
            tags = emptyList(),
            pages = listOf(source(listOf(line("Body", 0.1f)), figures = listOf(box))),
        )
        val layout = document.pages.single().layout
        val figure = layout.blocks.indexOfFirst { it.kind == BlockKind.FIGURE }
        assertThat(figure).isAtLeast(0)
        assertThat(cropper.boxes).containsExactly(box)
        assertThat(document.pages.single().pictures.keys).containsExactly(figure)
        assertThat(document.pages.single().pictures.getValue(figure).widthPx).isEqualTo(4)
    }

    @Test
    fun a_searchable_scan_keeps_its_words_as_text_and_not_as_a_picture_of_the_page() = runTest {
        // A scan with a recognised text layer: one picture covers the page, and every line lies on it.
        val cropper = RecordingCropper()
        val lines = (0 until 12).map { line("Scanned line $it of the letter.", 0.1f + it * 0.05f) }
        val document = builder(cropper).build(
            title = "Scan",
            created = "2026-10-17T10:00:00Z",
            language = "und",
            tags = emptyList(),
            pages = listOf(source(lines, figures = listOf(LayoutBox(0f, 0f, 1f, 1f)))),
        )
        val layout = document.pages.single().layout
        assertThat(layout.blocks.none { it.kind == BlockKind.FIGURE }).isTrue()
        assertThat(layout.blocks.joinToString(" ") { it.text }).contains("Scanned line 11 of the letter.")
        assertThat(cropper.boxes).isEmpty()
    }

    @Test
    fun a_large_photo_with_a_short_caption_on_it_stays_a_figure() = runTest {
        val cropper = RecordingCropper()
        val photo = LayoutBox(0.05f, 0.05f, 0.95f, 0.8f)
        val document = builder(cropper).build(
            title = "Photo",
            created = "2026-10-17T10:00:00Z",
            language = "und",
            tags = emptyList(),
            pages = listOf(
                source(
                    listOf(
                        line("Caption on the photo", 0.7f),
                        line("Body below the photo, first line", 0.85f),
                        line("Body below the photo, second line", 0.87f),
                        line("Body below the photo, third line", 0.89f),
                    ),
                    figures = listOf(photo),
                ),
            ),
        )
        assertThat(document.pages.single().layout.blocks.any { it.kind == BlockKind.FIGURE }).isTrue()
        assertThat(cropper.boxes).containsExactly(photo)
    }

    @Test
    fun the_page_picture_is_not_read_when_the_page_has_no_figure() = runTest {
        var reads = 0
        val cropper = RecordingCropper()
        builder(cropper).build(
            title = "Text only",
            created = "2026-10-17T10:00:00Z",
            language = "und",
            tags = emptyList(),
            pages = listOf(
                source(listOf(line("words", 0.1f)), picture = {
                    reads++
                    byteArrayOf(1)
                }),
            ),
        )
        assertThat(reads).isEqualTo(0)
        assertThat(cropper.boxes).isEmpty()
    }

    @Test
    fun a_figure_whose_page_picture_cannot_be_read_keeps_its_place_with_no_picture() = runTest {
        val cropper = RecordingCropper()
        val document = builder(cropper).build(
            title = "No picture",
            created = "2026-10-17T10:00:00Z",
            language = "und",
            tags = emptyList(),
            pages = listOf(
                source(
                    listOf(line("Body", 0.1f)),
                    figures = listOf(LayoutBox(0.1f, 0.5f, 0.5f, 0.7f)),
                    picture = { null },
                ),
            ),
        )
        assertThat(document.pages.single().pictures).isEmpty()
        assertThat(cropper.boxes).isEmpty()
        assertThat(document.pages.single().layout.blocks.any { it.kind == BlockKind.FIGURE }).isTrue()
    }

    @Test
    fun a_figure_the_cropper_cannot_cut_has_no_picture_but_keeps_its_place() = runTest {
        val document = builder(RecordingCropper(answer = false)).build(
            title = "Uncut",
            created = "2026-10-17T10:00:00Z",
            language = "und",
            tags = emptyList(),
            pages = listOf(source(listOf(line("Body", 0.1f)), figures = listOf(LayoutBox(0.1f, 0.5f, 0.5f, 0.7f)))),
        )
        assertThat(document.pages.single().pictures).isEmpty()
        assertThat(document.pages.single().layout.blocks.any { it.kind == BlockKind.FIGURE }).isTrue()
    }

    @Test
    fun a_document_with_no_pages_is_refused_because_a_document_has_a_page() = runTest {
        val failure = runCatching {
            builder(RecordingCropper()).build("Empty", "2026-10-17T10:00:00Z", "und", emptyList(), emptyList())
        }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun the_same_pages_give_the_same_document_every_time() = runTest {
        val pages = listOf(source(listOf(line("Same", 0.1f), line("text", 0.12f))))
        val a = builder(RecordingCropper()).build("Same", "2026-10-17T10:00:00Z", "und", emptyList(), pages)
        val b = builder(RecordingCropper()).build("Same", "2026-10-17T10:00:00Z", "und", emptyList(), pages)
        assertThat(a.pages.map { it.layout.blocks.map { block -> block.text } })
            .isEqualTo(b.pages.map { it.layout.blocks.map { block -> block.text } })
    }
}
