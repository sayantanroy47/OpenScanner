// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.net.Uri
import androidx.core.net.toUri
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.convert.ConversionFailure
import app.openscanner.core.domain.convert.FigureCropper
import app.openscanner.core.domain.convert.OfficeDocumentBuilder
import app.openscanner.core.domain.convert.PdfToOffice
import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.office.OfficeFormat
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.RasterizedPage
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

/**
 * The PDF to document tool's behaviour (M5 5.3): the chosen PDF, its page count, the format, the page range the person types, and the
 * save. The document engine and the rasterizer are fakes that return a real text page, so the office writer runs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalCoroutinesApi::class)
class PdfToOfficeViewModelTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val main = UnconfinedTestDispatcher()
    private val dispatchers: AppDispatchers = TestDispatchers(eager = true)

    @Before
    fun installMain() {
        Dispatchers.setMain(main)
    }

    @After
    fun restoreMain() {
        Dispatchers.resetMain()
    }

    /** One line of text per page, with a box for every character, so the layout has words to write. */
    private fun textPage(text: String): PdfPageText {
        val codePoints = (text + "\n").map { it.code }.toIntArray()
        val boxes = FloatArray(codePoints.size * 4)
        for (i in codePoints.indices) {
            if (codePoints[i] == PdfPageText.NEWLINE) continue
            boxes[4 * i] = 40f + i * 6f
            boxes[4 * i + 1] = 60f
            boxes[4 * i + 2] = 46f + i * 6f
            boxes[4 * i + 3] = 72f
        }
        return PdfPageText(codePoints, boxes)
    }

    private class FakeDocument(private val texts: List<PdfPageText>) : PdfDocument {
        override val pageCount: Int get() = texts.size

        override suspend fun pageSize(index: Int): PdfSize = PdfSize(595f, 842f)

        override suspend fun pageLabel(index: Int): String = (index + 1).toString()

        override suspend fun outline(): List<PdfOutlineItem> = emptyList()

        override suspend fun links(index: Int): List<PdfLink> = emptyList()

        override suspend fun renderTile(request: TileRequest): RenderedTile? = null

        override suspend fun pageText(index: Int): PdfPageText = texts[index]

        override suspend fun close() = Unit
    }

    private class FakeEngine(private val texts: List<PdfPageText>) : PdfEngine {
        override suspend fun open(source: PdfSource, password: String?): PdfDocument = FakeDocument(texts)
    }

    private class FakeRasterizer(private val count: Int) : DocumentRasterizer {
        override suspend fun pageCount(file: File): Int = count

        override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? =
            RasterizedPage(byteArrayOf(1), 1, 1)
    }

    /** Hands back the staged file it was given for the picked uri, or nothing when the copy fails. */
    private class FakePicks(private val staged: StagedFile?) : PickedFiles {
        override suspend fun copy(uris: List<Uri>): List<StagedFile> = listOfNotNull(staged)
    }

    /** The remembered check choice (C4), kept in memory; [stored] is what a settings file would hold. */
    private class MemoryChecks(var stored: Boolean = true) : ScannedTextChecks {
        override suspend fun wanted(): Boolean = stored

        override suspend fun setWanted(wanted: Boolean): Boolean {
            stored = wanted
            return true
        }
    }

    /** An output that records whether it was closed, so a test can check the stream is always let go. */
    private class TrackingOutput : OutputStream() {
        val bytes = ByteArrayOutputStream()
        var closed = false

        override fun write(b: Int) = bytes.write(b)

        override fun close() {
            closed = true
        }
    }

    private fun viewModel(
        staged: StagedFile?,
        pages: Int,
        texts: List<PdfPageText> = List(pages) { textPage("Page ${it + 1} words") },
        checks: ScannedTextChecks = MemoryChecks(),
    ): PdfToOfficeViewModel {
        val pdfToOffice = PdfToOffice(
            rasterizer = FakeRasterizer(pages),
            pdfEngine = FakeEngine(texts),
            builder = OfficeDocumentBuilder(FigureCropper { _, _ -> null }),
            recognizers = RecognizerRegistry(emptyList()),
            dispatchers = dispatchers,
        )
        return PdfToOfficeViewModel(FakePicks(staged), pdfToOffice, dispatchers, checks)
    }

    private fun staged(name: String = "Report.pdf"): StagedFile = StagedFile(temp.newFile(name), name)

    private val uri: Uri = "content://documents/report".toUri()

    @Test
    fun picking_a_pdf_with_pages_chooses_it_and_counts_its_pages() {
        val model = viewModel(staged(), pages = 2)
        model.onAction(PdfToOfficeAction.Picked(uri))
        val state = model.uiState.value
        assertThat(state.source?.displayName).isEqualTo("Report.pdf")
        assertThat(state.pageCount).isEqualTo(2)
        assertThat(state.phase).isEqualTo(ConvertPhase.Choosing)
        assertThat(state.pages).isEqualTo(PageRange.All)
    }

    @Test
    fun picking_a_pdf_that_will_not_open_fails_and_says_so() {
        val model = viewModel(staged(), pages = 0)
        model.onAction(PdfToOfficeAction.Picked(uri))
        assertThat(model.uiState.value.phase).isEqualTo(ConvertPhase.Failed(ConversionFailure.UNREADABLE_FILE))
        // The file is not kept as the chosen one, so no save is offered for it.
        assertThat(model.uiState.value.source).isNull()
    }

    @Test
    fun a_file_that_cannot_be_copied_fails_as_unreadable() {
        val model = viewModel(staged = null, pages = 2)
        model.onAction(PdfToOfficeAction.Picked(uri))
        assertThat(model.uiState.value.phase).isEqualTo(ConvertPhase.Failed(ConversionFailure.UNREADABLE_FILE))
        assertThat(model.uiState.value.source).isNull()
    }

    @Test
    fun the_format_is_the_one_chosen_and_word_is_the_default() {
        val model = viewModel(staged(), pages = 1)
        assertThat(model.uiState.value.format).isEqualTo(OfficeFormat.DOCX)
        model.onAction(PdfToOfficeAction.SetFormat(OfficeFormat.MARKDOWN))
        assertThat(model.uiState.value.format).isEqualTo(OfficeFormat.MARKDOWN)
    }

    @Test
    fun a_page_range_outside_the_document_is_refused_and_the_last_good_one_is_kept() {
        val model = viewModel(staged(), pages = 2)
        model.onAction(PdfToOfficeAction.Picked(uri))
        model.onAction(PdfToOfficeAction.SetPages("1-2"))
        assertThat(model.uiState.value.pages).isEqualTo(PageRange.Span(1, 2))
        model.onAction(PdfToOfficeAction.SetPages("9"))
        assertThat(model.uiState.value.pagesValid).isFalse()
        assertThat(model.uiState.value.pages).isEqualTo(PageRange.Span(1, 2))
    }

    @Test
    fun saving_writes_the_document_and_reports_it_done() {
        val model = viewModel(staged(), pages = 2)
        model.onAction(PdfToOfficeAction.Picked(uri))
        model.onAction(PdfToOfficeAction.SetFormat(OfficeFormat.JSON))
        val output = TrackingOutput()
        model.onAction(PdfToOfficeAction.Save(output))
        assertThat(model.uiState.value.phase).isEqualTo(ConvertPhase.Done)
        val text = String(output.bytes.toByteArray(), Charsets.UTF_8)
        assertThat(text).contains("\"pageCount\": 2")
        assertThat(text).contains("Page 2 words")
        assertThat(output.closed).isTrue()
    }

    @Test
    fun saving_a_pdf_with_no_text_reports_it_and_still_closes_the_stream() {
        val pdfToOffice = PdfToOffice(
            rasterizer = FakeRasterizer(1),
            pdfEngine = FakeEngine(listOf(PdfPageText.EMPTY)),
            builder = OfficeDocumentBuilder(FigureCropper { _, _ -> null }),
            recognizers = RecognizerRegistry(emptyList()),
            dispatchers = dispatchers,
        )
        val model = PdfToOfficeViewModel(FakePicks(staged()), pdfToOffice, dispatchers, MemoryChecks())
        model.onAction(PdfToOfficeAction.Picked(uri))
        val output = TrackingOutput()
        model.onAction(PdfToOfficeAction.Save(output))
        assertThat(model.uiState.value.phase).isEqualTo(ConvertPhase.Failed(ConversionFailure.NO_TEXT))
        assertThat(output.closed).isTrue()
    }

    @Test
    fun saving_with_nothing_chosen_writes_nothing_and_lets_the_stream_go() {
        val model = viewModel(staged(), pages = 1)
        val output = TrackingOutput()
        model.onAction(PdfToOfficeAction.Save(output))
        assertThat(model.uiState.value.phase).isEqualTo(ConvertPhase.Choosing)
        assertThat(output.bytes.size()).isEqualTo(0)
        assertThat(output.closed).isTrue()
    }

    @Test
    fun reset_goes_back_to_choosing_after_a_save() {
        val model = viewModel(staged(), pages = 1)
        model.onAction(PdfToOfficeAction.Picked(uri))
        model.onAction(PdfToOfficeAction.Save(TrackingOutput()))
        assertThat(model.uiState.value.phase).isEqualTo(ConvertPhase.Done)
        model.onAction(PdfToOfficeAction.Reset)
        assertThat(model.uiState.value.phase).isEqualTo(ConvertPhase.Choosing)
    }

    @Test
    fun the_choice_not_to_check_scanned_text_is_remembered_from_the_last_session() {
        // C4: "Do not check scanned text again" outlives the screen.
        val model = viewModel(staged(), pages = 1, checks = MemoryChecks(stored = false))

        assertThat(model.uiState.value.reviewWanted).isFalse()
    }

    @Test
    fun the_switch_turns_the_check_back_on_and_stores_it() {
        val checks = MemoryChecks(stored = false)
        val model = viewModel(staged(), pages = 1, checks = checks)

        model.onAction(PdfToOfficeAction.SetReviewWanted(true))

        assertThat(model.uiState.value.reviewWanted).isTrue()
        assertThat(checks.stored).isTrue()
    }
}
