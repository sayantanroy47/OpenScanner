// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The office export entry point (M5 5.3): the files each format makes, their names, and the names' safety. */
class OfficeExportTest {
    private val document = Fixtures.document()

    private fun files(format: OfficeFormat, base: String = Fixtures.TITLE) = OfficeExport.files(format, document, base)

    // ---- Formats ---------------------------------------------------------------------------------------------------

    @Test
    fun each_format_has_its_extension_and_media_type() {
        assertThat(OfficeFormat.DOCX.extension).isEqualTo("docx")
        assertThat(OfficeFormat.DOCX.mimeType).isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        assertThat(OfficeFormat.PPTX.extension).isEqualTo("pptx")
        assertThat(OfficeFormat.PPTX.mimeType).isEqualTo("application/vnd.openxmlformats-officedocument.presentationml.presentation")
        assertThat(OfficeFormat.HTML.extension).isEqualTo("html")
        assertThat(OfficeFormat.HTML.mimeType).isEqualTo("text/html")
        assertThat(OfficeFormat.MARKDOWN.extension).isEqualTo("zip")
        assertThat(OfficeFormat.MARKDOWN.mimeType).isEqualTo("application/zip")
        assertThat(OfficeFormat.JSON.extension).isEqualTo("json")
        assertThat(OfficeFormat.JSON.mimeType).isEqualTo("application/json")
        assertThat(OfficeFormat.EPUB.extension).isEqualTo("epub")
        assertThat(OfficeFormat.EPUB.mimeType).isEqualTo("application/epub+zip")
    }

    @Test
    fun only_markdown_is_a_bundle_of_several_files_and_the_rest_are_single_documents() {
        assertThat(OfficeFormat.entries.filter { it.isBundle }).containsExactly(OfficeFormat.MARKDOWN)
    }

    @Test
    fun the_deliverable_of_a_single_file_format_is_that_file() {
        listOf(OfficeFormat.DOCX, OfficeFormat.PPTX, OfficeFormat.HTML, OfficeFormat.JSON, OfficeFormat.EPUB).forEach { format ->
            assertThat(OfficeExport.deliverable(format, document, Fixtures.TITLE)).isEqualTo(files(format).single())
        }
    }

    @Test
    fun the_deliverable_of_markdown_is_a_zip_holding_the_note_and_its_pictures() {
        val zip = OfficeExport.deliverable(OfficeFormat.MARKDOWN, document, Fixtures.TITLE)
        assertThat(zip.name).isEqualTo("Quarterly review.zip")
        assertThat(zip.mimeType).isEqualTo("application/zip")
        val members = Fixtures.unzip(zip.bytes)
        assertThat(members.keys).containsExactly("Quarterly review.md", "Quarterly-review-figure-p1-12.png")
        assertThat(String(members.getValue("Quarterly review.md"), Charsets.UTF_8)).startsWith("---\n")
        assertThat(members.getValue("Quarterly-review-figure-p1-12.png").contentEquals(files(OfficeFormat.MARKDOWN)[1].bytes))
            .isTrue()
    }

    @Test
    fun the_deliverable_is_the_same_bytes_every_time() {
        assertThat(OfficeExport.deliverable(OfficeFormat.MARKDOWN, document, "x")).isEqualTo(
            OfficeExport.deliverable(OfficeFormat.MARKDOWN, document, "x"),
        )
    }

    // ---- The files a format makes ----------------------------------------------------------------------------------

    @Test
    fun every_single_file_format_makes_exactly_one_file_named_from_the_title() {
        listOf(OfficeFormat.DOCX, OfficeFormat.PPTX, OfficeFormat.HTML, OfficeFormat.JSON, OfficeFormat.EPUB).forEach { format ->
            val made = files(format)
            assertThat(made.map { it.name }).containsExactly("Quarterly review.${format.extension}")
            assertThat(made.single().mimeType).isEqualTo(format.mimeType)
            assertThat(made.single().bytes).isNotEmpty()
        }
    }

    @Test
    fun a_docx_is_a_zip_and_a_pptx_is_a_zip_and_an_epub_starts_with_its_mimetype() {
        val docx = files(OfficeFormat.DOCX).single().bytes
        val pptx = files(OfficeFormat.PPTX).single().bytes
        val epub = files(OfficeFormat.EPUB).single().bytes
        assertThat(docx.take(2).toList()).containsExactly(0x50.toByte(), 0x4B.toByte()).inOrder()
        assertThat(pptx.take(2).toList()).containsExactly(0x50.toByte(), 0x4B.toByte()).inOrder()
        assertThat(epub.take(2).toList()).containsExactly(0x50.toByte(), 0x4B.toByte()).inOrder()
        assertThat(String(epub, 30, "mimetype".length + 1 + "application/epub+zip".length, Charsets.UTF_8))
            .contains("application/epub+zip")
    }

    @Test
    fun the_html_and_json_files_are_utf8_text() {
        val html = String(files(OfficeFormat.HTML).single().bytes, Charsets.UTF_8)
        assertThat(html).startsWith("<!DOCTYPE html>")
        val json = String(files(OfficeFormat.JSON).single().bytes, Charsets.UTF_8)
        assertThat(json).contains("\"schema\": \"openscanner.structured-text\"")
    }

    @Test
    fun markdown_makes_the_note_and_one_picture_beside_it() {
        val made = files(OfficeFormat.MARKDOWN)
        assertThat(made.map { it.name }).containsExactly(
            "Quarterly review.md",
            "Quarterly-review-figure-p1-12.png",
        ).inOrder()
        assertThat(made[0].mimeType).isEqualTo("text/markdown")
        assertThat(made[1].mimeType).isEqualTo("image/png")
        assertThat(String(made[0].bytes, Charsets.UTF_8)).contains("(Quarterly-review-figure-p1-12.png)")
    }

    @Test
    fun a_document_with_no_pictures_makes_a_markdown_note_alone() {
        val plain = OfficeDocument(
            "Plain",
            listOf(
                OfficePage(
                    0,
                    595f,
                    842f,
                    app.openscanner.engine.ocr.layout.PageLayout(0, emptyList(), 1),
                ),
            ),
            Fixtures.CREATED,
        )
        assertThat(OfficeExport.files(OfficeFormat.MARKDOWN, plain, "Plain").map { it.name }).containsExactly("Plain.md")
    }

    @Test
    fun the_same_document_makes_the_same_files_every_time() {
        OfficeFormat.entries.forEach { format ->
            assertThat(files(format)).isEqualTo(files(format))
        }
    }

    @Test
    fun a_file_made_from_the_same_bytes_is_equal_and_different_bytes_are_not() {
        val a = OfficeFile("a.txt", "text/plain", byteArrayOf(1, 2))
        assertThat(a).isEqualTo(OfficeFile("a.txt", "text/plain", byteArrayOf(1, 2)))
        assertThat(a).isNotEqualTo(OfficeFile("a.txt", "text/plain", byteArrayOf(1, 3)))
        assertThat(a).isNotEqualTo(OfficeFile("b.txt", "text/plain", byteArrayOf(1, 2)))
        assertThat(a.hashCode()).isEqualTo(OfficeFile("a.txt", "text/plain", byteArrayOf(1, 2)).hashCode())
    }

    // ---- File names ------------------------------------------------------------------------------------------------

    @Test
    fun characters_a_file_name_cannot_hold_become_hyphens() {
        assertThat(OfficeExport.fileStem("Report: Q4/2026?")).isEqualTo("Report- Q4-2026-")
    }

    @Test
    fun a_control_character_becomes_a_hyphen() {
        assertThat(OfficeExport.fileStem("a\u0001b")).isEqualTo("a-b")
    }

    @Test
    fun whitespace_runs_fold_to_one_space_and_the_ends_are_trimmed() {
        assertThat(OfficeExport.fileStem("  two   words  ")).isEqualTo("two words")
    }

    @Test
    fun leading_and_trailing_dots_and_spaces_are_removed() {
        assertThat(OfficeExport.fileStem(". name .")).isEqualTo("name")
    }

    @Test
    fun a_name_that_is_empty_after_cleaning_becomes_document() {
        assertThat(OfficeExport.fileStem("   ")).isEqualTo("Document")
        assertThat(OfficeExport.fileStem("...")).isEqualTo("Document")
        assertThat(OfficeExport.fileStem("")).isEqualTo("Document")
    }

    @Test
    fun a_long_name_is_cut_to_a_length_every_file_system_takes() {
        val long = "x".repeat(300)
        assertThat(OfficeExport.fileStem(long)).hasLength(120)
    }

    @Test
    fun a_long_name_in_a_script_of_wide_characters_fits_the_255_bytes_a_file_name_may_have() {
        // 120 Chinese characters are 360 bytes of UTF-8: a note named after them could not be unzipped.
        val stem = OfficeExport.fileStem("年".repeat(300))
        assertThat(stem.toByteArray(Charsets.UTF_8).size).isAtMost(200)
        assertThat(stem).isEqualTo("年".repeat(66))
    }

    @Test
    fun a_cut_never_splits_an_emoji_in_half() {
        val stem = OfficeExport.fileStem("a" + "😀".repeat(100))
        assertThat(stem.toByteArray(Charsets.UTF_8).size).isAtMost(200)
        assertThat(Character.isHighSurrogate(stem.last())).isFalse()
    }

    @Test
    fun a_name_with_a_quote_or_angle_bracket_is_cleaned() {
        assertThat(OfficeExport.fileStem("a\"b<c>d|e*f\\g")).isEqualTo("a-b-c-d-e-f-g")
    }

    @Test
    fun the_file_name_uses_the_cleaned_stem_with_the_format_extension() {
        val made = OfficeExport.files(OfficeFormat.HTML, document, "Bills/2026")
        assertThat(made.single().name).isEqualTo("Bills-2026.html")
    }

    @Test
    fun a_non_ascii_title_keeps_its_letters_in_the_file_name() {
        assertThat(OfficeExport.fileStem("Résumé café")).isEqualTo("Résumé café")
    }
}
