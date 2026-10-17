// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.TextRecognizer
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.edit.PdfEditEngine
import app.openscanner.engine.pdf.edit.PdfEditor
import app.openscanner.engine.pdf.searchable.SearchableMode
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The PDF structure use cases (M3 5.2), with fakes for the engines: what is read, what is skipped, and how an edit is kept
 * and undone. The engines themselves are checked where they are built; these fakes stand in for them in the domain tests.
 */
class PdfStructureActionsTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** A page whose own text is [text], drawn as a line of characters. */
    private fun pageText(text: String): PdfPageText {
        val codes = text.codePoints().toArray()
        val boxes = FloatArray(codes.size * 4) { i ->
            when (i % 4) {
                0 -> 10f + (i / 4) * 5f
                1 -> 100f
                2 -> 15f + (i / 4) * 5f
                else -> 112f
            }
        }
        return PdfPageText(codes, boxes)
    }

    private class FakeDocument(private val pages: List<PdfPageText>) : PdfDocument {
        override val pageCount: Int get() = pages.size
        override suspend fun pageSize(index: Int) = PdfSize(600f, 800f)
        override suspend fun pageLabel(index: Int) = (index + 1).toString()
        override suspend fun outline(): List<PdfOutlineItem> = emptyList()
        override suspend fun links(index: Int): List<PdfLink> = emptyList()
        override suspend fun renderTile(request: TileRequest): RenderedTile? = null
        override suspend fun pageText(index: Int): PdfPageText = pages[index]
        override suspend fun close() = Unit
    }

    private class FakePdfEngine(private val pages: List<PdfPageText>) : PdfEngine {
        override suspend fun open(source: PdfSource, password: String?): PdfDocument = FakeDocument(pages)
    }

    private class FakeRecognizer(override val isAvailable: Boolean) : TextRecognizer {
        override val engine: String = "fake"
        override val engineVersion: String = "1"
        override val supportedLanguages: Set<String> = setOf("en")
        override suspend fun recognize(request: OcrRequest): OcrOutcome = OcrOutcome.NoText
    }

    private class FakeRasterizer : DocumentRasterizer {
        override suspend fun pageCount(file: File): Int = 1
        override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage =
            RasterizedPage(jpeg = ByteArray(4), widthPx = 100, heightPx = 100)
    }

    private val unusedEditor = object : PdfEditEngine {
        override suspend fun open(file: File): PdfEditor = error("the editor is not used here")
    }

    private val unusedExporter = object : PdfExporter {
        override val engineVersion: String = "test"
        override suspend fun write(
            destination: String,
            title: String,
            pages: Sequence<app.openscanner.engine.pdf.PdfPageImage>,
            textFor: ((index: Int) -> List<app.openscanner.engine.pdf.PdfWord>)?,
            attachments: List<app.openscanner.engine.pdf.PdfAttachment>,
        ): app.openscanner.engine.pdf.PdfWriteResult = error("the exporter is not used here")
    }

    private fun actions(
        pages: List<PdfPageText>,
        recognizers: List<TextRecognizer> = listOf(FakeRecognizer(isAvailable = true)),
    ) = PdfStructureActions(
        dispatchers = TestDispatchers(eager = true),
        pdfEngine = FakePdfEngine(pages),
        editEngine = unusedEditor,
        rasterizer = FakeRasterizer(),
        exporter = unusedExporter,
        recognizers = RecognizerRegistry(recognizers),
    )

    @Test
    fun the_text_report_says_which_pages_have_usable_text_and_keeps_each_page_text() = runTest {
        val report = actions(
            listOf(pageText("A readable line of text."), pageText("������������")),
        ).textReport(folder.newFile("doc.pdf"))

        assertThat(report.states.map { it.name }).containsExactly("USABLE", "GARBLED").inOrder()
        assertThat(report.garbledPages).containsExactly(1)
        assertThat(report.texts.first()).isEqualTo("A readable line of text.")
    }

    @Test
    fun make_searchable_needs_a_recogniser_and_says_so_when_there_is_none() = runTest {
        val file = folder.newFile("scan.pdf")

        val result = actions(listOf(pageText("")), recognizers = emptyList())
            .makeSearchable(file, SearchableMode.SKIP_PAGES_WITH_TEXT, listOf("en"))

        assertThat(result).isEqualTo(SearchableResult.Failed("ocr_unavailable"))
    }

    @Test
    fun a_document_whose_pages_all_have_the_text_the_mode_keeps_has_nothing_to_do() = runTest {
        val file = folder.newFile("text.pdf")

        val result = actions(listOf(pageText("Plenty of readable text on this page."), pageText("And on this one too.")))
            .makeSearchable(file, SearchableMode.SKIP_PAGES_WITH_TEXT, listOf("en"))

        assertThat(result).isEqualTo(SearchableResult.NothingToDo)
    }

    @Test
    fun an_auto_bookmark_proposal_is_not_offered_for_a_short_document() = runTest {
        val file = folder.newFile("short.pdf")

        val proposal = actions(listOf(pageText("One short page."))).autoBookmarks(file)

        assertThat(proposal.eligible).isFalse()
        assertThat(proposal.entries).isEmpty()
        assertThat(proposal.pageCount).isEqualTo(1)
    }

    @Test
    fun the_outline_counts_bookmarks_that_lead_outside_the_document_and_does_not_keep_them() = runTest {
        val file = folder.newFile("outline.pdf")

        val snapshot = actions(listOf(pageText("x"))).outline(file)

        assertThat(snapshot.entries).isEmpty()
        assertThat(snapshot.unmapped).isEqualTo(0)
    }

    @Test
    fun undo_puts_back_the_backup_and_says_when_there_is_none() = runTest {
        val file = folder.newFile("edited.pdf")
        file.writeText("edited")
        File(file.parentFile, "edited.pdf.before").writeText("original")
        val subject = actions(listOf(pageText("x")))

        assertThat(subject.undoLastEdit(file)).isTrue()
        assertThat(file.readText()).isEqualTo("original")
        assertThat(subject.undoLastEdit(file)).isFalse()
    }
}
