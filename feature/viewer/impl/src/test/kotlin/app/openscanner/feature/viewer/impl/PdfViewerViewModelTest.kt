// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfViewMode
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfLinkTarget
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The ViewModel of the viewer, against a fake document and a fake library: what the person does becomes what they see. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfViewerViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val id = DocumentId("doc-1")

    /** Pages of a fixed size with the given text, labels and links; every tile request is recorded. */
    private class FakeDocument(
        val sizes: List<PdfSize> = List(3) { PdfSize(612f, 792f) },
        val labels: List<String> = emptyList(),
        val text: Map<Int, String> = emptyMap(),
        val links: Map<Int, List<PdfLink>> = emptyMap(),
        val outline: List<PdfOutlineItem> = emptyList(),
    ) : PdfDocument {
        override val pageCount: Int get() = sizes.size
        val renders = mutableListOf<TileRequest>()
        var closed = false

        override suspend fun pageSize(index: Int): PdfSize = sizes[index]

        override suspend fun pageLabel(index: Int): String = labels.getOrElse(index) { "${index + 1}" }

        override suspend fun outline(): List<PdfOutlineItem> = outline

        override suspend fun links(index: Int): List<PdfLink> = links[index].orEmpty()

        override suspend fun renderTile(request: TileRequest): RenderedTile? {
            renders += request
            return RenderedTile(request.width, request.height, ByteArray(request.width * request.height * 4))
        }

        override suspend fun pageText(index: Int): PdfPageText {
            val line = text[index].orEmpty()
            val codes = line.codePoints().toArray() + PdfPageText.NEWLINE
            val boxes = FloatArray(codes.size * 4)
            codes.forEachIndexed { column, _ ->
                boxes[4 * column] = column * 10f
                boxes[4 * column + 2] = column * 10f + 10f
                boxes[4 * column + 3] = 12f
            }
            return PdfPageText(codes, boxes)
        }

        override suspend fun close() {
            closed = true
        }
    }

    private class FakeEngine(
        val document: FakeDocument? = FakeDocument(),
        val refuse: PdfOpenFailure? = null,
    ) : PdfEngine {
        /** How many times the viewer has opened a file, so a test can see a reopen. */
        var opens = 0

        override suspend fun open(file: File): PdfDocument {
            opens++
            refuse?.let { throw PdfOpenException(it) }
            return checkNotNull(document)
        }
    }

    private class FakeLibrary(
        var file: File? = File("contract.pdf"),
        var mode: PdfViewMode = PdfViewMode.CONTINUOUS,
    ) : ViewerLibrary {
        val saved = mutableListOf<PdfViewMode>()

        override suspend fun title(id: DocumentId): String = "Contract"

        override suspend fun pdfFile(id: DocumentId): File? = file

        override suspend fun viewMode(id: DocumentId): PdfViewMode = mode

        override suspend fun setViewMode(id: DocumentId, mode: PdfViewMode) {
            saved += mode
            this.mode = mode
        }

        override fun fileChanges(id: DocumentId): kotlinx.coroutines.flow.Flow<Unit> = changes

        val changes = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    }

    private fun viewModel(
        engine: PdfEngine = FakeEngine(),
        library: ViewerLibrary = FakeLibrary(),
    ) = PdfViewerViewModel(id, library, engine)

    /** Lays the pages out in a 400 by 700 viewport, which is what a phone gives the viewer. */
    private fun PdfViewerViewModel.laidOut() {
        onAction(PdfViewerAction.Viewport(400f, 700f))
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun a_written_file_is_read_again_so_the_pages_come_from_the_new_file() = runTest(dispatcher) {
        val engine = FakeEngine()
        val library = FakeLibrary()
        val model = viewModel(engine = engine, library = library)
        advanceUntilIdle()
        assertThat(engine.opens).isEqualTo(1)
        // A signature was finalised over the document: the viewer hears it and opens the file again.
        library.changes.tryEmit(Unit)
        advanceUntilIdle()
        assertThat(engine.opens).isEqualTo(2)
        assertThat(model.state.value.loading).isFalse()
        assertThat(model.state.value.failure).isNull()
    }

    @Test
    fun a_document_with_no_file_is_not_found() = runTest(dispatcher) {
        val model = viewModel(library = FakeLibrary(file = null))
        advanceUntilIdle()
        assertThat(model.state.value.failure).isEqualTo(ViewerFailure.NOT_FOUND)
        assertThat(model.state.value.loading).isFalse()
    }

    @Test
    fun each_refusal_of_the_engine_has_its_own_failure() = runTest(dispatcher) {
        val expected = mapOf(
            PdfOpenFailure.PASSWORD_REQUIRED to ViewerFailure.PASSWORD,
            PdfOpenFailure.UNREADABLE to ViewerFailure.UNREADABLE,
            PdfOpenFailure.NO_PAGES to ViewerFailure.NO_PAGES,
        )
        for ((reason, failure) in expected) {
            val model = viewModel(engine = FakeEngine(refuse = reason))
            advanceUntilIdle()
            assertThat(model.state.value.failure).isEqualTo(failure)
        }
    }

    @Test
    fun a_document_opens_with_its_title_count_and_saved_view_mode() = runTest(dispatcher) {
        val library = FakeLibrary(mode = PdfViewMode.SPREAD)
        val model = viewModel(library = library)
        advanceUntilIdle()

        val state = model.state.value
        assertThat(state.title).isEqualTo("Contract")
        assertThat(state.pageCount).isEqualTo(3)
        assertThat(state.viewMode).isEqualTo(PdfViewMode.SPREAD)
        assertThat(state.loading).isFalse()
        assertThat(state.failure).isNull()
    }

    @Test
    fun the_sizes_of_the_pages_are_read_and_the_layout_is_made() = runTest(dispatcher) {
        val document = FakeDocument(sizes = listOf(PdfSize(612f, 792f), PdfSize(300f, 300f), PdfSize(612f, 792f)))
        val model = viewModel(engine = FakeEngine(document))
        advanceUntilIdle()
        model.laidOut()

        assertThat(model.state.value.sizes).hasSize(3)
        assertThat(model.state.value.layout!!.frames).hasSize(3)
    }

    @Test
    fun a_viewport_asks_for_the_preview_of_the_first_page() = runTest(dispatcher) {
        val document = FakeDocument()
        val model = viewModel(engine = FakeEngine(document))
        advanceUntilIdle()
        model.laidOut()

        assertThat(document.renders.any { it.page == 0 }).isTrue()
    }

    @Test
    fun zoom_is_kept_between_a_quarter_and_sixteen_times_fit_width() = runTest(dispatcher) {
        val model = viewModel()
        advanceUntilIdle()
        model.laidOut()

        model.onAction(PdfViewerAction.Zoom(zoom = 99f, focusX = 200f, focusY = 300f))
        assertThat(model.state.value.zoom).isEqualTo(ViewerZoom.MAX)
        model.onAction(PdfViewerAction.Zoom(zoom = 0.001f, focusX = 200f, focusY = 300f))
        assertThat(model.state.value.zoom).isEqualTo(ViewerZoom.MIN)
    }

    @Test
    fun a_double_tap_zooms_to_a_reading_size_and_back_to_fit() = runTest(dispatcher) {
        val model = viewModel()
        advanceUntilIdle()
        model.laidOut()

        model.onAction(PdfViewerAction.DoubleTap(200f, 300f))
        assertThat(model.state.value.zoom).isEqualTo(ViewerZoom.DOUBLE_TAP)
        model.onAction(PdfViewerAction.DoubleTap(200f, 300f))
        assertThat(model.state.value.zoom).isEqualTo(1f)
    }

    @Test
    fun the_chrome_hides_while_reading_down_and_comes_back_when_going_up() = runTest(dispatcher) {
        val model = viewModel()
        advanceUntilIdle()
        model.laidOut()

        model.onAction(PdfViewerAction.Moved(dx = 0f, dy = 40f))
        assertThat(model.state.value.chromeVisible).isFalse()
        model.onAction(PdfViewerAction.Moved(dx = 0f, dy = -40f))
        assertThat(model.state.value.chromeVisible).isTrue()
    }

    @Test
    fun a_small_movement_does_not_toggle_the_chrome() = runTest(dispatcher) {
        val model = viewModel()
        advanceUntilIdle()
        model.laidOut()

        model.onAction(PdfViewerAction.Moved(dx = 0f, dy = 5f))
        model.onAction(PdfViewerAction.Moved(dx = 0f, dy = 5f))
        assertThat(model.state.value.chromeVisible).isTrue()
    }

    @Test
    fun a_tap_on_a_link_to_a_page_jumps_there_and_back_returns() = runTest(dispatcher) {
        val linkBox = PdfRect(10f, 10f, 200f, 60f)
        val document = FakeDocument(links = mapOf(0 to listOf(PdfLink(linkBox, PdfLinkTarget.Page(2)))))
        val model = viewModel(engine = FakeEngine(document))
        advanceUntilIdle()
        model.laidOut()
        val frame = model.state.value.layout!!.frames[0]
        // A point in the link's box, converted from points to the screen (the page starts at its frame, scrolled to 0).
        val scale = model.state.value.layout!!.pixelsPerPoint
        model.onAction(PdfViewerAction.Tap(frame.left + 50f * scale, frame.top + 30f * scale))
        advanceUntilIdle()

        assertThat(model.state.value.currentPage).isEqualTo(2)
        assertThat(model.state.value.canGoBack).isTrue()
        model.onAction(PdfViewerAction.Back)
        advanceUntilIdle()
        assertThat(model.state.value.currentPage).isEqualTo(0)
        assertThat(model.state.value.canGoForward).isTrue()
    }

    @Test
    fun a_tap_on_a_link_outside_the_document_asks_before_anything_else() = runTest(dispatcher) {
        val document = FakeDocument(
            links = mapOf(0 to listOf(PdfLink(PdfRect(0f, 0f, 500f, 500f), PdfLinkTarget.External("https://example.org")))),
        )
        val model = viewModel(engine = FakeEngine(document))
        advanceUntilIdle()
        model.laidOut()
        val frame = model.state.value.layout!!.frames[0]
        model.onAction(PdfViewerAction.Tap(frame.left + 5f, frame.top + 5f))
        advanceUntilIdle()

        assertThat(model.state.value.externalLink).isEqualTo("https://example.org")
        model.onAction(PdfViewerAction.ExternalLinkClosed)
        assertThat(model.state.value.externalLink).isNull()
    }

    @Test
    fun a_tap_away_from_any_link_toggles_the_chrome() = runTest(dispatcher) {
        val model = viewModel()
        advanceUntilIdle()
        model.laidOut()
        model.onAction(PdfViewerAction.Tap(0f, 0f))
        advanceUntilIdle()
        assertThat(model.state.value.chromeVisible).isFalse()
    }

    @Test
    fun going_to_a_page_by_number_and_by_label() = runTest(dispatcher) {
        val document = FakeDocument(sizes = List(5) { PdfSize(612f, 792f) }, labels = listOf("i", "ii", "1", "2", "A-3"))
        val model = viewModel(engine = FakeEngine(document))
        advanceUntilIdle()
        model.laidOut()

        model.onAction(PdfViewerAction.GoToText("3"))
        advanceUntilIdle()
        assertThat(model.state.value.currentPage).isEqualTo(2)

        model.onAction(PdfViewerAction.GoToText("a-3"))
        advanceUntilIdle()
        assertThat(model.state.value.currentPage).isEqualTo(4)
    }

    @Test
    fun a_number_or_label_that_is_not_there_says_so() = runTest(dispatcher) {
        val model = viewModel()
        advanceUntilIdle()
        model.laidOut()

        model.onAction(PdfViewerAction.GoToText("99"))
        advanceUntilIdle()
        assertThat(model.state.value.goToMissing).isTrue()
        assertThat(model.state.value.currentPage).isEqualTo(0)
    }

    @Test
    fun an_outline_entry_to_a_page_goes_there_and_closes_the_panel() = runTest(dispatcher) {
        val document = FakeDocument(outline = listOf(PdfOutlineItem("Chapter 2", 0, PdfLinkTarget.Page(2))))
        val model = viewModel(engine = FakeEngine(document))
        advanceUntilIdle()
        model.laidOut()
        model.onAction(PdfViewerAction.ShowPanel(ViewerPanel.OUTLINE))
        advanceUntilIdle()
        assertThat(model.state.value.outline).hasSize(1)

        model.onAction(PdfViewerAction.OutlineItem(model.state.value.outline!!.single()))
        advanceUntilIdle()

        assertThat(model.state.value.currentPage).isEqualTo(2)
        assertThat(model.state.value.panel).isNull()
    }

    @Test
    fun the_view_mode_is_saved_and_the_reader_stays_on_the_same_page() = runTest(dispatcher) {
        val library = FakeLibrary()
        val model = viewModel(library = library)
        advanceUntilIdle()
        model.laidOut()
        model.onAction(PdfViewerAction.GoTo(1))
        advanceUntilIdle()

        model.onAction(PdfViewerAction.ViewMode(PdfViewMode.SINGLE_PAGE))
        advanceUntilIdle()

        assertThat(library.saved).containsExactly(PdfViewMode.SINGLE_PAGE)
        assertThat(model.state.value.viewMode).isEqualTo(PdfViewMode.SINGLE_PAGE)
        assertThat(model.state.value.currentPage).isEqualTo(1)
    }

    @Test
    fun choosing_the_mode_already_shown_saves_nothing() = runTest(dispatcher) {
        val library = FakeLibrary()
        val model = viewModel(library = library)
        advanceUntilIdle()
        model.onAction(PdfViewerAction.ViewMode(PdfViewMode.CONTINUOUS))
        advanceUntilIdle()
        assertThat(library.saved).isEmpty()
    }

    @Test
    fun a_search_streams_its_hits_and_next_and_previous_wrap_around() = runTest(dispatcher) {
        val document = FakeDocument(text = mapOf(0 to "cat and cat", 2 to "a cat"))
        val model = viewModel(engine = FakeEngine(document))
        advanceUntilIdle()
        model.laidOut()

        model.onAction(PdfViewerAction.Search(open = true))
        model.onAction(PdfViewerAction.SearchText("cat"))
        advanceUntilIdle()
        assertThat(model.state.value.search.hits.map { it.page }).containsExactly(0, 0, 2).inOrder()
        assertThat(model.state.value.search.running).isFalse()

        model.onAction(PdfViewerAction.SearchStep(1))
        advanceUntilIdle()
        assertThat(model.state.value.search.active).isEqualTo(0)
        model.onAction(PdfViewerAction.SearchStep(-1))
        advanceUntilIdle()
        assertThat(model.state.value.search.active).isEqualTo(2)
        assertThat(model.state.value.currentPage).isEqualTo(2)
    }

    @Test
    fun a_query_still_being_typed_is_debounced_so_only_the_last_one_searches() = runTest(dispatcher) {
        val document = FakeDocument(text = mapOf(0 to "alpha beta"))
        val model = viewModel(engine = FakeEngine(document))
        advanceUntilIdle()
        model.laidOut()
        model.onAction(PdfViewerAction.Search(open = true))

        model.onAction(PdfViewerAction.SearchText("a"))
        model.onAction(PdfViewerAction.SearchText("al"))
        model.onAction(PdfViewerAction.SearchText("alp"))
        advanceUntilIdle()

        assertThat(model.state.value.search.hits.map { it.excerpt }).hasSize(1)
        assertThat(model.state.value.search.query).isEqualTo("alp")
    }

    @Test
    fun closing_the_search_clears_its_hits() = runTest(dispatcher) {
        val document = FakeDocument(text = mapOf(0 to "cat"))
        val model = viewModel(engine = FakeEngine(document))
        advanceUntilIdle()
        model.laidOut()
        model.onAction(PdfViewerAction.Search(open = true))
        model.onAction(PdfViewerAction.SearchText("cat"))
        advanceUntilIdle()

        model.onAction(PdfViewerAction.Search(open = false))
        advanceUntilIdle()

        assertThat(model.state.value.search.open).isFalse()
        assertThat(model.state.value.search.hits).isEmpty()
    }

    @Test
    fun a_blank_query_finds_nothing() = runTest(dispatcher) {
        val model = viewModel()
        advanceUntilIdle()
        model.laidOut()
        model.onAction(PdfViewerAction.Search(open = true))
        model.onAction(PdfViewerAction.SearchText("   "))
        advanceUntilIdle()
        assertThat(model.state.value.search.hits).isEmpty()
        assertThat(model.state.value.search.running).isFalse()
    }

    @Test
    fun thumbnails_on_screen_are_asked_for() = runTest(dispatcher) {
        val document = FakeDocument(sizes = List(20) { PdfSize(612f, 792f) })
        val model = viewModel(engine = FakeEngine(document))
        advanceUntilIdle()
        model.laidOut()
        model.onAction(PdfViewerAction.ThumbnailsVisible(first = 10, last = 12))

        // The renderer runs a few tiles at once and starts the next when one ends; the bitmap hop runs on a real thread,
        // so the test lets both settle rather than assuming an order.
        settle {
            document.renders.any { it.page == 10 } && document.renders.any { it.page == 11 } &&
                document.renders.any { it.page == 12 }
        }

        val thumbs = document.renders.filter { it.width <= ViewerPlan.THUMBNAIL_EDGE_PX && it.page in 10..12 }
        assertThat(thumbs.map { it.page }.toSet()).containsExactly(10, 11, 12)
    }

    /** Runs the test's scheduler and yields to real threads until [done] holds, for up to five seconds. */
    private fun TestScope.settle(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + SETTLE_MS
        while (!done() && System.currentTimeMillis() < deadline) {
            advanceUntilIdle()
            Thread.sleep(SETTLE_STEP_MS)
        }
    }

    @Test
    fun the_document_is_closed_when_the_viewer_is_left() = runTest(dispatcher) {
        val document = FakeDocument()
        val model = viewModel(engine = FakeEngine(document))
        advanceUntilIdle()
        model.laidOut()

        model.onCleared()
        advanceUntilIdle()

        assertThat(document.closed).isTrue()
    }

    private companion object {
        const val SETTLE_MS = 5_000L
        const val SETTLE_STEP_MS = 5L
    }
}
