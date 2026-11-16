// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.domain.convert.FigureCropper
import app.openscanner.core.domain.convert.OfficeDocumentBuilder
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.layout.LayoutLine
import app.openscanner.engine.ocr.layout.LayoutPage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.time.Instant

/** A library document written as an office file through the export registry (M5 5.3): the files, their names, and what is refused. */
class OfficeExporterTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dispatchers = TestDispatchers(eager = true)

    private val document = Document(
        id = DocumentId("d1"),
        title = "Quarterly review",
        createdAt = Instant.parse("2026-10-17T10:00:00Z"),
        updatedAt = Instant.parse("2026-10-17T10:00:00Z"),
    )

    /** A cropper that never cuts a figure: the scans these tests use have none. */
    private val noFigures = FigureCropper { _, _ -> null }

    /** The recognised lines of each page: page 0 has words, page 1 has none, page 2 has a heading and a line. */
    private val lines: suspend (Document, Int) -> LayoutPage? = { _, index ->
        when (index) {
            0 -> LayoutPage(listOf(line("First page words", 0.1f)))
            2 -> LayoutPage(listOf(line("Third page", 0.1f), line("and its second line", 0.12f)))
            else -> null
        }
    }

    private fun line(text: String, top: Float) = LayoutLine(text, 0.1f, top, 0.6f, top + 0.015f)

    private fun page(index: Int) = ExportPage(index, ByteArray(4) { it.toByte() }, 595, 842)

    private fun exporter(format: ExportFormat, source: suspend (Document, Int) -> LayoutPage? = lines) =
        OfficeExporter(format, dispatchers, OfficeDocumentBuilder(noFigures), source)

    private fun destination(name: String) = File(folder.root, "out/$name").absolutePath

    @Test
    fun a_docx_is_written_to_the_destination_with_its_name_and_media_type() = runTest {
        val path = destination("review.docx")
        val artifact = exporter(ExportFormat.DOCX).export(document, listOf(page(0)), ExportSpec(ExportFormat.DOCX), path)
        val written = File(path)
        assertThat(written.exists()).isTrue()
        assertThat(artifact.path).isEqualTo(written.absolutePath)
        assertThat(artifact.sizeBytes).isEqualTo(written.length())
        assertThat(artifact.format).isEqualTo(ExportFormat.DOCX)
        assertThat(artifact.mimeType).isEqualTo(ExportFormat.DOCX.mimeType)
        assertThat(artifact.displayName).endsWith(".docx")
    }

    @Test
    fun the_creation_time_is_the_persons_own_clock_so_a_note_made_after_midnight_has_that_days_date() {
        // 20:00 UTC on the 17th is half past one on the 18th in India: the note's date is the 18th, not the UTC day before.
        val stamp = OfficeExporter.localTimestamp(
            Instant.parse("2026-10-17T20:00:00.456Z").toEpochMilliseconds(),
            java.time.ZoneId.of("Asia/Kolkata"),
        )

        assertThat(stamp).isEqualTo("2026-10-18T01:30:00+05:30")
        assertThat(OfficeExporter.localTimestamp(0L, java.time.ZoneOffset.UTC)).isEqualTo("1970-01-01T00:00:00Z")
    }

    @Test
    fun the_zip_formats_begin_with_the_zip_signature() = runTest {
        listOf(ExportFormat.DOCX, ExportFormat.PPTX, ExportFormat.EPUB, ExportFormat.MARKDOWN).forEach { format ->
            val path = destination("review.${format.id}")
            exporter(format).export(document, listOf(page(0)), ExportSpec(format), path)
            val head = File(path).readBytes().take(2).toList()
            assertThat(head).containsExactly(0x50.toByte(), 0x4B.toByte()).inOrder()
        }
    }

    @Test
    fun markdown_is_delivered_as_a_zip_named_with_the_zip_extension() = runTest {
        val artifact = exporter(ExportFormat.MARKDOWN).export(
            document,
            listOf(page(0)),
            ExportSpec(ExportFormat.MARKDOWN),
            destination("note.zip"),
        )
        assertThat(artifact.displayName).endsWith(".zip")
        assertThat(artifact.mimeType).isEqualTo("application/zip")
    }

    @Test
    fun html_and_json_are_written_as_text_with_their_own_media_types() = runTest {
        val html = exporter(ExportFormat.HTML).export(document, listOf(page(0)), ExportSpec(ExportFormat.HTML), destination("a.html"))
        assertThat(File(html.path).readText()).startsWith("<!DOCTYPE html>")
        assertThat(html.mimeType).isEqualTo("text/html")

        val json = exporter(ExportFormat.JSON).export(document, listOf(page(0)), ExportSpec(ExportFormat.JSON), destination("a.json"))
        assertThat(File(json.path).readText()).contains("\"schema\": \"openscanner.structured-text\"")
        assertThat(json.mimeType).isEqualTo("application/json")
    }

    @Test
    fun a_page_with_no_text_stays_in_the_structured_text_so_the_page_numbers_match() = runTest {
        val path = destination("pages.json")
        exporter(ExportFormat.JSON).export(
            document,
            listOf(page(0), page(1), page(2)),
            ExportSpec(ExportFormat.JSON),
            path,
        )
        val text = File(path).readText()
        assertThat(text).contains("\"pageCount\": 3")
        assertThat(text).contains("First page words")
        assertThat(text).contains("and its second line")
    }

    @Test
    fun a_document_with_no_pages_is_refused_with_its_reason() = runTest {
        val failure = runCatching {
            exporter(ExportFormat.DOCX).export(document, emptyList(), ExportSpec(ExportFormat.DOCX), destination("x.docx"))
        }.exceptionOrNull()
        assertThat(failure).isInstanceOf(ExportException::class.java)
        assertThat((failure as ExportException).reasonKey).isEqualTo("export_no_pages")
    }

    @Test
    fun a_document_with_no_text_on_any_page_is_refused_and_no_file_is_written() = runTest {
        val path = destination("empty.docx")
        val failure = runCatching {
            exporter(ExportFormat.DOCX, source = { _, _ -> null }).export(
                document,
                listOf(page(0), page(1)),
                ExportSpec(ExportFormat.DOCX),
                path,
            )
        }.exceptionOrNull()
        assertThat((failure as ExportException).reasonKey).isEqualTo("export_no_text")
        assertThat(File(path).exists()).isFalse()
    }

    @Test
    fun a_format_that_is_not_an_office_document_cannot_be_given_to_this_exporter() {
        val failure = runCatching { exporter(ExportFormat.PDF) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun the_same_document_gives_the_same_bytes_every_time() = runTest {
        val first = destination("first.epub")
        val second = destination("second.epub")
        exporter(ExportFormat.EPUB).export(document, listOf(page(0), page(2)), ExportSpec(ExportFormat.EPUB), first)
        exporter(ExportFormat.EPUB).export(document, listOf(page(0), page(2)), ExportSpec(ExportFormat.EPUB), second)
        assertThat(File(first).readBytes().contentEquals(File(second).readBytes())).isTrue()
    }

    @Test
    fun a_file_name_comes_from_the_filename_setting_when_one_is_given() = runTest {
        val artifact = exporter(ExportFormat.HTML).export(
            document,
            listOf(page(0)),
            ExportSpec(ExportFormat.HTML, filename = "Invoice 42"),
            destination("invoice.html"),
        )
        assertThat(artifact.displayName).isEqualTo("Invoice 42.html")
    }

    @Test
    fun the_destination_folder_is_made_when_it_is_missing() = runTest {
        val path = File(folder.root, "deep/er/out.html").absolutePath
        exporter(ExportFormat.HTML).export(document, listOf(page(0)), ExportSpec(ExportFormat.HTML), path)
        assertThat(File(path).exists()).isTrue()
    }
}
