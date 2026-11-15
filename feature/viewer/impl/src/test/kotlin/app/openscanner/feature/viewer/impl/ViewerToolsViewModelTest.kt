// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfViewMode
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerToolsViewModelTest {
    /** A document of text-only pages. A page is drawn as white paper, so it has no content box. */
    private class TextDocument(private val pages: List<String>) : PdfDocument {
        override val pageCount: Int get() = pages.size

        override suspend fun pageText(index: Int): PdfPageText {
            val codes = ArrayList<Int>()
            val boxes = ArrayList<Float>()
            pages[index].codePoints().toArray().forEachIndexed { column, cp ->
                codes += cp
                boxes += listOf(50f + column * 10f, 100f, 60f + column * 10f, 112f)
            }
            codes += PdfPageText.NEWLINE
            boxes += listOf(0f, 0f, 0f, 0f)
            return PdfPageText(codes.toIntArray(), boxes.toFloatArray())
        }

        override suspend fun pageSize(index: Int): PdfSize = PdfSize(612f, 792f)

        override suspend fun pageLabel(index: Int): String = (index + 1).toString()

        override suspend fun outline(): List<PdfOutlineItem> = emptyList()

        override suspend fun links(index: Int): List<PdfLink> = emptyList()

        override suspend fun renderTile(request: TileRequest): RenderedTile =
            RenderedTile(request.width, request.height, ByteArray(request.width * request.height * 4) { 0xff.toByte() })

        override suspend fun close() = Unit
    }

    /** Opens [document], or refuses the file as unreadable when there is none, as the engine does for a damaged PDF. */
    private class FixedEngine(private val document: PdfDocument?) : PdfEngine {
        override suspend fun open(source: PdfSource, password: String?): PdfDocument =
            document ?: throw PdfOpenException(PdfOpenFailure.UNREADABLE, "fixture is not a PDF")
    }

    /** Opens [document] only with [secret]: without a password, or with another, it refuses the file as the engine does for a protected PDF. */
    private class LockedEngine(private val document: PdfDocument, private val secret: String) : PdfEngine {
        override suspend fun open(source: PdfSource, password: String?): PdfDocument = when {
            password == null -> throw PdfOpenException(PdfOpenFailure.PASSWORD_REQUIRED, "locked")
            password != secret -> throw PdfOpenException(PdfOpenFailure.WRONG_PASSWORD, "wrong password")
            else -> document
        }
    }

    private class FixedLibrary(file: File?) : FakeViewerLibrary(file = file)

    private val id = DocumentId("fixture")
    private val existing = File("fixture.pdf")

    private companion object {
        /** How long a test waits for the reflow text, which is built off the main thread. */
        const val READY_TIMEOUT_MS = 10_000L
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** The model with a tool sheet open, as the screen has it when a tool is in use: the copy is opened for that sheet. */
    private fun viewModel(
        document: PdfDocument? = TextDocument(listOf("Alpha beta gamma. Delta epsilon.", "Zeta eta theta")),
        file: File? = existing,
    ) = ViewerToolsViewModel(id, FixedLibrary(file), FixedEngine(document), TestDispatchers(eager = true)).also { it.toolOpened() }

    @Test
    fun the_reflow_text_is_read_for_every_page_and_marked_ready() = runBlocking {
        val model = viewModel()
        // The reflow is read when the reflow tool asks for it, not when the document opens.
        model.loadReflow()

        // The blocks are built off the main thread, so the test waits until the reflow is marked ready.
        val state = withTimeout(READY_TIMEOUT_MS) { model.state.first { it.reflowReady } }
        assertThat(state.loading).isFalse()
        assertThat(state.reflowReady).isTrue()
        assertThat(state.reflow.map { it.page }).containsExactly(0, 1).inOrder()
    }

    @Test
    fun a_document_that_cannot_be_found_fails_as_not_found() {
        val model = viewModel(file = null)

        assertThat(model.state.value.failure).isEqualTo(ViewerFailure.NOT_FOUND)
        assertThat(model.state.value.loading).isFalse()
    }

    @Test
    fun a_document_the_engine_refuses_fails_as_unreadable() {
        val model = viewModel(document = null)

        assertThat(model.state.value.failure).isEqualTo(ViewerFailure.UNREADABLE)
    }

    @Test
    fun a_protected_file_opens_for_the_tools_with_the_password_the_viewer_used() = runBlocking {
        val model = ViewerToolsViewModel(
            id,
            FixedLibrary(existing),
            LockedEngine(TextDocument(listOf("Alpha beta gamma.")), secret = "secret"),
            TestDispatchers(eager = true),
        )
        model.toolOpened()
        // Without the password the tools cannot read the file, and say so.
        assertThat(model.state.value.failure).isEqualTo(ViewerFailure.PASSWORD)

        model.useOpenPassword("secret")

        assertThat(model.state.value.failure).isNull()
        model.loadReflow()
        val ready = withTimeout(READY_TIMEOUT_MS) { model.state.first { it.reflowReady } }
        assertThat(ready.reflow).isNotEmpty()
    }

    @Test
    fun a_search_on_a_file_the_tools_cannot_open_is_not_left_searching() {
        val model = viewModel(document = null)

        model.search("eta", caseSensitive = false, ignoreDiacritics = false)

        assertThat(model.state.value.regex.running).isFalse()
    }

    @Test
    fun the_pattern_search_finds_hits_and_says_so() = runBlocking {
        val model = viewModel()

        model.search("eta", caseSensitive = false, ignoreDiacritics = false)
        // The matching runs off the main thread, so the test waits until the search has finished.
        val regex = withTimeout(READY_TIMEOUT_MS) { model.state.first { !it.regex.running }.regex }

        assertThat(regex.invalid).isFalse()
        // "beta" on page one and "Zeta", "eta" and "theta" on page two all contain it.
        assertThat(regex.hits.map { it.page }).containsAtLeast(0, 1)
        assertThat(regex.stopped).isFalse()
    }

    @Test
    fun a_pattern_that_does_not_compile_reports_why_and_finds_nothing() {
        val model = viewModel()

        model.search("(broken", caseSensitive = false, ignoreDiacritics = false)

        val regex = model.state.value.regex
        assertThat(regex.invalid).isTrue()
        assertThat(regex.hits).isEmpty()
        assertThat(regex.running).isFalse()
    }

    @Test
    fun a_blank_pattern_clears_the_search_without_an_error() {
        val model = viewModel()
        model.search("eta", caseSensitive = false, ignoreDiacritics = false)

        model.search("", caseSensitive = false, ignoreDiacritics = false)

        assertThat(model.state.value.regex.hits).isEmpty()
        assertThat(model.state.value.regex.invalid).isFalse()
    }

    @Test
    fun a_table_is_read_from_the_rectangle_drawn_on_its_page() {
        val model = viewModel()

        model.selectTable(page = 0, selection = PdfRect(40f, 90f, 200f, 120f))

        val state = model.state.value
        assertThat(state.tablePage).isEqualTo(0)
        assertThat(state.tableReading).isFalse()
        assertThat(state.table?.rows).isNotEmpty()
    }

    @Test
    fun clearing_the_table_forgets_the_selection() {
        val model = viewModel()
        model.selectTable(page = 0, selection = PdfRect(40f, 90f, 200f, 120f))

        model.clearTable()

        assertThat(model.state.value.table).isNull()
        assertThat(model.state.value.tablePage).isEqualTo(-1)
        assertThat(model.state.value.tableRect).isNull()
    }

    @Test
    fun the_reflow_sliders_stay_within_their_range() {
        val model = viewModel()

        model.setReflowTextScale(9f)
        model.setReflowLineSpacing(0f)

        assertThat(model.state.value.reflowTextScale).isEqualTo(ViewerToolsViewModel.MAX_TEXT_SCALE)
        assertThat(model.state.value.reflowLineSpacing).isEqualTo(ViewerToolsViewModel.MIN_LINE_SPACING)
    }

    @Test
    fun a_closed_active_content_notice_stays_closed_for_the_document() {
        val model = viewModel()
        assertThat(model.activeContentNoticeClosed.value).isFalse()
        model.closeActiveContentNotice()
        // The screen layer that showed it may leave and come back; the model still says closed (D3-010).
        assertThat(model.activeContentNoticeClosed.value).isTrue()
    }
}
