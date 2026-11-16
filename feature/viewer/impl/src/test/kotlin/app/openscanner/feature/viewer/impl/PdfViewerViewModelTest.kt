// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.data.pdf.PdfReadingState
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfReadingPosition
import app.openscanner.core.model.PdfReadingTheme
import app.openscanner.core.model.PdfViewMode
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAnnotationDocument
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.PdfTextQuads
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
import app.openscanner.engine.pdf.viewer.PdfSource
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

    /**
     * Opens the document unless it is [refuse]d. A document with [password] set needs that password: with none it refuses with
     * PASSWORD_REQUIRED, and with another one WRONG_PASSWORD. Every open is recorded with the password it was given.
     */
    private class FakeEngine(
        val document: PdfDocument? = FakeDocument(),
        val refuse: PdfOpenFailure? = null,
        val password: String? = null,
    ) : PdfEngine {
        val sources = mutableListOf<PdfSource>()
        val passwordsGiven = mutableListOf<String?>()

        override suspend fun open(source: PdfSource, password: String?): PdfDocument {
            sources += source
            passwordsGiven += password
            refuse?.let { throw PdfOpenException(it) }
            if (this.password != null) {
                when {
                    password.isNullOrEmpty() -> throw PdfOpenException(PdfOpenFailure.PASSWORD_REQUIRED)
                    password != this.password -> throw PdfOpenException(PdfOpenFailure.WRONG_PASSWORD)
                }
            }
            return checkNotNull(document)
        }
    }

    /**
     * A document that can be annotated, over the pages of [FakeDocument]. The annotations written into it are kept in memory; [save]
     * only clears the unsaved flag, as the native document does once the changes are in the file.
     */
    private class AnnotatableDocument(private val pages: FakeDocument = FakeDocument()) :
        PdfDocument by pages, PdfAnnotationDocument {
        private val written = mutableListOf<PdfAnnotation>()
        private var nextId = 10
        var unsaved = false
        var saves = 0

        /** Every annotation in the document, in the order they were written. */
        val all: List<PdfAnnotation> get() = written.toList()

        override suspend fun annotations(page: Int): List<PdfAnnotation> = written.filter { it.page == page }

        override suspend fun add(annotation: PdfAnnotation): PdfAnnotation {
            val at = annotation.withId(nextId++)
            written += at
            unsaved = true
            return at
        }

        override suspend fun update(annotation: PdfAnnotation): Boolean {
            val at = written.indexOfFirst { it.id == annotation.id }
            if (at < 0) return false
            written[at] = annotation
            unsaved = true
            return true
        }

        override suspend fun remove(page: Int, id: Int): Boolean {
            val removed = written.removeAll { it.page == page && it.id == id }
            if (removed) unsaved = true
            return removed
        }

        override suspend fun flatten(): Boolean {
            if (written.isEmpty()) return false
            written.clear()
            unsaved = true
            return true
        }

        override suspend fun textQuads(page: Int): PdfTextQuads = PdfTextQuads.EMPTY

        override suspend fun hasUnsavedChanges(): Boolean = unsaved

        override suspend fun save(): Boolean {
            if (!unsaved) return false
            saves++
            unsaved = false
            return true
        }
    }

    private class FakeLibrary(
        var file: File? = File("contract.pdf"),
        var mode: PdfViewMode = PdfViewMode.CONTINUOUS,
        var reading: PdfReadingState = PdfReadingState.DEFAULT,
        var trim: Boolean = false,
    ) : ViewerLibrary {
        override suspend fun snapshotPdf(id: DocumentId, reason: String): Boolean = true

        override suspend fun editCopy(id: DocumentId): File? = null

        override suspend fun replacePdf(id: DocumentId, edited: File, pageCount: Int): Boolean = true

        override suspend fun discardEditCopy(copy: File) = Unit

        override suspend fun trimMargins(id: DocumentId): Boolean = trim

        override suspend fun setTrimMargins(id: DocumentId, trim: Boolean) {
            this.trim = trim
        }

        val saved = mutableListOf<PdfViewMode>()
        val savedPositions = mutableListOf<PdfReadingPosition>()
        val savedThemes = mutableListOf<PdfReadingTheme>()
        val savedKeepAwake = mutableListOf<Boolean>()
        val passwords = mutableMapOf<String, String>()

        override suspend fun title(id: DocumentId): String = "Contract"

        override suspend fun document(id: DocumentId): app.openscanner.core.model.Document? = null

        override suspend fun pdfFile(id: DocumentId): File? = file

        override suspend fun snapshotBeforeChange(id: DocumentId, tool: String): Boolean = true

        override suspend fun viewMode(id: DocumentId): PdfViewMode = mode

        override suspend fun setViewMode(id: DocumentId, mode: PdfViewMode) {
            saved += mode
            this.mode = mode
        }

        override fun fileChanges(id: DocumentId): kotlinx.coroutines.flow.Flow<Unit> = changes

        val changes = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 4)

        override suspend fun annotationStyles(): RecentStyles = RecentStyles()

        override suspend fun saveAnnotationStyles(styles: RecentStyles) = Unit

        override suspend fun reading(id: DocumentId): PdfReadingState = reading

        override suspend fun setTheme(id: DocumentId, theme: PdfReadingTheme) {
            savedThemes += theme
            reading = reading.copy(theme = theme)
        }

        override suspend fun setKeepAwake(id: DocumentId, keepAwake: Boolean) {
            savedKeepAwake += keepAwake
            reading = reading.copy(keepAwake = keepAwake)
        }

        override suspend fun savePosition(id: DocumentId, position: PdfReadingPosition) {
            savedPositions += position
            reading = reading.copy(position = position)
        }

        override suspend fun rememberedPassword(key: String): String? = passwords[key]

        override suspend fun rememberPassword(key: String, password: String) {
            passwords[key] = password
        }

        override suspend fun forgetPassword(key: String) {
            passwords.remove(key)
        }
    }

    /** Outside files in memory: a name, a descriptor that is closed when released, and what was remembered about each. */
    private class FakeExternals(
        val names: Map<String, String> = emptyMap(),
        val grantKept: Boolean = true,
        val available: Boolean = true,
        val queued: Boolean = true,
    ) : ExternalPdfs {
        val opened = mutableListOf<FakeDescriptor>()
        val recorded = mutableListOf<Triple<String, String, Boolean>>()
        val addedToLibrary = mutableListOf<String>()

        override suspend fun displayName(uri: String): String = names[uri] ?: uri

        override suspend fun open(uri: String): ReadableDescriptor? {
            if (!available) return null
            return FakeDescriptor(fd = 40 + opened.size).also { opened += it }
        }

        override suspend fun keepReadAccess(uri: String): Boolean = grantKept

        override suspend fun remember(uri: String, displayName: String, readPersisted: Boolean) {
            recorded += Triple(uri, displayName, readPersisted)
        }

        override suspend fun addToLibrary(uri: String): AddToLibraryResult {
            addedToLibrary += uri
            return if (queued) AddToLibraryResult.QUEUED else AddToLibraryResult.NOT_QUEUED
        }
    }

    private class FakeDescriptor(override val fd: Int) : ReadableDescriptor {
        var closed = false

        override fun close() {
            closed = true
        }
    }

    @Test
    fun a_document_whose_file_was_replaced_is_opened_again_so_the_change_shows() {
        val engine = FakeEngine()
        val model = viewModel(engine = engine, library = FakeLibrary())
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(engine.sources).hasSize(1)

        model.onAction(PdfViewerAction.DocumentChanged)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(engine.sources).hasSize(2)
        assertThat(model.state.value.loading).isFalse()
        assertThat(model.state.value.failure).isNull()
    }

    @Test
    fun fit_page_zooms_a_tall_page_to_its_height_and_any_other_zoom_clears_it() {
        val tall = FakeDocument(sizes = List(3) { PdfSize(612f, 1200f) })
        val model = viewModel(engine = FakeEngine(tall))
        dispatcher.scheduler.advanceUntilIdle()
        model.laidOut()

        model.onAction(PdfViewerAction.FitPage(true))
        dispatcher.scheduler.advanceUntilIdle()
        // The viewport is 400 by 700: the page is 612 by 1200 points. Continuous pages keep a 16-pixel gutter on each side at every zoom
        // (ViewerLayout, A7-010), so fit-width is 400 - 2 * 16 = 368 pixels for the page's 612 points, and its height there is 1200 * 368 / 612.
        assertThat(model.state.value.fitPage).isTrue()
        assertThat(model.state.value.zoom).isWithin(0.001f).of(700f / (1200f * 368f / 612f))

        model.onAction(PdfViewerAction.FitPage(false))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(model.state.value.fitPage).isFalse()
        assertThat(model.state.value.zoom).isEqualTo(1f)

        model.onAction(PdfViewerAction.FitPage(true))
        model.onAction(PdfViewerAction.Zoom(2f, 200f, 350f))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(model.state.value.fitPage).isFalse()
    }

    /** Opens an annotatable copy of [file] with [recovery] for its kept copies, which the test may read and write directly. */
    private fun annotatableViewModel(file: File, recovery: AnnotationRecovery, document: AnnotatableDocument = AnnotatableDocument()) =
        viewModel(engine = FakeEngine(document), library = FakeLibrary(file = file), recovery = recovery)

    /** A PDF file on disk for the viewer to open, so its version (size and time) is real. */
    private fun pdfOnDisk(): File = kotlin.io.path.createTempFile("contract", ".pdf").toFile().apply { writeBytes(ByteArray(64)) }

    /** Draws one rectangle on page 0 in annotate mode, as a finger does, and lets the keep run once the person has paused. */
    private fun PdfViewerViewModel.drawRectangleAndPause() {
        onAction(PdfViewerAction.Annotate(AnnotateAction.Activate(true)))
        onAction(PdfViewerAction.Annotate(AnnotateAction.SelectTool(AnnotateTool.RECTANGLE)))
        onAction(PdfViewerAction.Annotate(AnnotateAction.Press(0, PdfPoint(10f, 10f), 1f, stylus = false)))
        onAction(PdfViewerAction.Annotate(AnnotateAction.Drag(0, PdfPoint(50f, 50f), 1f)))
        onAction(PdfViewerAction.Annotate(AnnotateAction.Release(0, PdfPoint(50f, 50f))))
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun a_mark_not_yet_saved_is_kept_and_offered_when_the_document_is_opened_again() {
        val file = pdfOnDisk()
        val recovery = FileAnnotationRecovery(kotlin.io.path.createTempDirectory("recovery").toFile())
        val first = annotatableViewModel(file, recovery)
        dispatcher.scheduler.advanceUntilIdle()
        first.drawRectangleAndPause()
        assertThat(first.state.value.annotate.unsaved).isTrue()
        assertThat(recovery.has(id.value, fileVersionOf(file))).isTrue()

        // The process is killed here: the first viewer is never closed, and nothing is saved. The next open finds the copy.
        val second = annotatableViewModel(file, recovery)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(second.state.value.unsavedRecovered).isTrue()
    }

    @Test
    fun restoring_the_kept_marks_puts_them_back_and_keeps_them_until_a_save_writes_them() {
        val file = pdfOnDisk()
        val recovery = FileAnnotationRecovery(kotlin.io.path.createTempDirectory("recovery").toFile())
        annotatableViewModel(file, recovery).also { dispatcher.scheduler.advanceUntilIdle() }.drawRectangleAndPause()
        val document = AnnotatableDocument()
        val second = annotatableViewModel(file, recovery, document)
        dispatcher.scheduler.advanceUntilIdle()

        second.onAction(PdfViewerAction.RestoreUnsaved)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(second.state.value.unsavedRecovered).isFalse()
        assertThat(second.state.value.annotate.active).isTrue()
        assertThat(document.all).hasSize(1)
        assertThat(document.all.single().kind).isEqualTo(AnnotationKind.RECTANGLE)
        // Restored marks are not in the file yet, so the copy stays until a save writes them.
        assertThat(recovery.has(id.value, fileVersionOf(file))).isTrue()

        second.onAction(PdfViewerAction.Annotate(AnnotateAction.Save))
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(document.saves).isEqualTo(1)
        assertThat(recovery.has(id.value, fileVersionOf(file))).isFalse()
    }

    @Test
    fun a_copy_made_against_another_version_of_the_file_is_not_offered() {
        val file = pdfOnDisk()
        val recovery = FileAnnotationRecovery(kotlin.io.path.createTempDirectory("recovery").toFile())
        recovery.write(id.value, "0-0", "<xfdf/>")

        val model = annotatableViewModel(file, recovery)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(model.state.value.unsavedRecovered).isFalse()
    }

    @Test
    fun a_save_of_the_file_after_the_copy_was_kept_means_the_copy_is_not_offered() {
        val file = pdfOnDisk()
        val recovery = FileAnnotationRecovery(kotlin.io.path.createTempDirectory("recovery").toFile())
        val first = annotatableViewModel(file, recovery)
        dispatcher.scheduler.advanceUntilIdle()
        first.drawRectangleAndPause()
        // The file is written with the marks (as a save before the process died would do): its version changes.
        file.writeBytes(ByteArray(96))

        val second = annotatableViewModel(file, recovery)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(second.state.value.unsavedRecovered).isFalse()
    }

    @Test
    fun the_file_changing_after_the_offer_means_the_marks_are_not_put_back_and_the_person_is_told() {
        val file = pdfOnDisk()
        val recovery = FileAnnotationRecovery(kotlin.io.path.createTempDirectory("recovery").toFile())
        annotatableViewModel(file, recovery).also { dispatcher.scheduler.advanceUntilIdle() }.drawRectangleAndPause()
        val document = AnnotatableDocument()
        val second = annotatableViewModel(file, recovery, document)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(second.state.value.unsavedRecovered).isTrue()
        file.writeBytes(ByteArray(96))

        second.onAction(PdfViewerAction.RestoreUnsaved)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(document.all).isEmpty()
        assertThat(second.state.value.unsavedRecovered).isFalse()
        assertThat(second.state.value.annotationsDiscarded).isTrue()
        assertThat(recovery.read(id.value, fileVersionOf(file))).isNull()
    }

    @Test
    fun discarding_the_offer_forgets_the_kept_marks() {
        val file = pdfOnDisk()
        val recovery = FileAnnotationRecovery(kotlin.io.path.createTempDirectory("recovery").toFile())
        annotatableViewModel(file, recovery).also { dispatcher.scheduler.advanceUntilIdle() }.drawRectangleAndPause()
        val document = AnnotatableDocument()
        val second = annotatableViewModel(file, recovery, document)
        dispatcher.scheduler.advanceUntilIdle()

        second.onAction(PdfViewerAction.DiscardUnsaved)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(second.state.value.unsavedRecovered).isFalse()
        assertThat(document.all).isEmpty()
        assertThat(recovery.has(id.value, fileVersionOf(file))).isFalse()
    }

    @Test
    fun a_pending_offer_keeps_its_copy_until_the_person_decides() {
        val file = pdfOnDisk()
        val recovery = FileAnnotationRecovery(kotlin.io.path.createTempDirectory("recovery").toFile())
        annotatableViewModel(file, recovery).also { dispatcher.scheduler.advanceUntilIdle() }.drawRectangleAndPause()
        val before = recovery.read(id.value, fileVersionOf(file))
        val second = annotatableViewModel(file, recovery)
        dispatcher.scheduler.advanceUntilIdle()

        // A new mark made while the offer waits is not written over the copy that is being offered.
        second.drawRectangleAndPause()

        assertThat(second.state.value.unsavedRecovered).isTrue()
        assertThat(recovery.read(id.value, fileVersionOf(file))).isEqualTo(before)
    }

    private fun viewModel(
        engine: PdfEngine = FakeEngine(),
        library: ViewerLibrary = FakeLibrary(),
        externals: ExternalPdfs = FakeExternals(),
        fills: FillSignLibrary = FakeFillSignLibrary(),
        recovery: AnnotationRecovery = FileAnnotationRecovery(kotlin.io.path.createTempDirectory("recovery").toFile()),
    ) = PdfViewerViewModel(
        ViewerSource.Library(id), library, externals, engine, noRecogniserFallback(), fills,
        TestDispatchers(scheduler = dispatcher.scheduler), recovery,
    )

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
        assertThat(engine.sources).hasSize(1)
        // A signature was finalised over the document: the viewer hears it and opens the file again.
        library.changes.tryEmit(Unit)
        advanceUntilIdle()
        assertThat(engine.sources).hasSize(2)
        assertThat(model.state.value.loading).isFalse()
        assertThat(model.state.value.failure).isNull()
    }

    @Test
    fun a_written_file_is_reopened_with_the_password_it_opened_with_and_does_not_ask_again() = runTest(dispatcher) {
        val engine = FakeEngine(password = "secret")
        val library = FakeLibrary()
        library.passwords[app.openscanner.core.data.pdf.PdfPasswordRepository.documentKey(id)] = "secret"
        val model = viewModel(engine = engine, library = library)
        advanceUntilIdle()
        assertThat(model.state.value.failure).isNull()
        library.changes.tryEmit(Unit)
        advanceUntilIdle()
        // Both opens used the password the document was already open with: no prompt, no failure.
        assertThat(engine.passwordsGiven).containsExactly("secret", "secret").inOrder()
        assertThat(model.state.value.passwordPrompt).isNull()
        assertThat(model.state.value.failure).isNull()
    }

    @Test
    fun a_document_with_no_file_is_not_found() = runTest(dispatcher) {
        val model = viewModel(library = FakeLibrary(file = null))
        advanceUntilIdle()
        assertThat(model.state.value.failure).isEqualTo(ViewerFailure.NOT_FOUND)
        assertThat(model.state.value.loading).isFalse()
    }

    /** An engine whose open fails with something that is not a refusal, as a worker that stopped while opening would. */
    private class StoppedEngine : PdfEngine {
        override suspend fun open(source: PdfSource, password: String?): PdfDocument = throw java.io.IOException("the worker stopped")
    }

    @Test
    fun an_open_that_stops_for_another_reason_says_the_file_cannot_be_read() = runTest(dispatcher) {
        val model = viewModel(engine = StoppedEngine())
        advanceUntilIdle()
        assertThat(model.state.value.loading).isFalse()
        assertThat(model.state.value.failure).isEqualTo(ViewerFailure.UNREADABLE)
    }

    @Test
    fun each_refusal_of_the_engine_has_its_own_failure() = runTest(dispatcher) {
        // A password refusal is not a failure any more: it asks for the password (its own tests cover that).
        val expected = mapOf(
            PdfOpenFailure.UNREADABLE to ViewerFailure.UNREADABLE,
            PdfOpenFailure.NO_PAGES to ViewerFailure.NO_PAGES,
            PdfOpenFailure.UNSAFE to ViewerFailure.UNSAFE,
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
    fun a_drag_on_the_scrubber_is_one_step_back_to_where_it_began() = runTest(dispatcher) {
        val model = viewModel()
        advanceUntilIdle()
        model.laidOut()

        // The drag reports each page it passes; only its first report records the place it began from.
        model.onAction(PdfViewerAction.Scrub(1, start = true))
        model.onAction(PdfViewerAction.Scrub(2, start = false))
        advanceUntilIdle()
        assertThat(model.state.value.currentPage).isEqualTo(2)

        model.onAction(PdfViewerAction.Back)
        advanceUntilIdle()

        assertThat(model.state.value.currentPage).isEqualTo(0)
        assertThat(model.state.value.canGoBack).isFalse()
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
    fun a_find_that_ignores_accents_finds_the_word_written_without_them() = runTest(dispatcher) {
        val document = FakeDocument(text = mapOf(0 to "a café here"))
        val model = viewModel(engine = FakeEngine(document))
        advanceUntilIdle()
        model.laidOut()

        model.onAction(PdfViewerAction.Search(open = true))
        model.onAction(PdfViewerAction.SearchText("cafe"))
        advanceUntilIdle()
        assertThat(model.state.value.search.hits).isEmpty()

        model.onAction(PdfViewerAction.SearchAccents(true))
        advanceUntilIdle()
        assertThat(model.state.value.search.hits.map { it.page }).containsExactly(0)
        assertThat(model.state.value.search.running).isFalse()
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

    // --- The loupe of Fill & Sign (M4 4.1, FR-FRM-002) ------------------------------------------------------------------

    @Test
    fun the_loupe_draws_its_region_when_asked_and_keeps_the_last_one_until_the_next_is_ready() = runTest(dispatcher) {
        val document = FakeDocument()
        val model = viewModel(engine = FakeEngine(document))
        advanceUntilIdle()
        model.laidOut()
        val scale = checkNotNull(model.state.value.layout).pixelsPerPoint
        val request = LoupeRequest(
            page = 0,
            pageX = 300f,
            pageY = 400f,
            screenX = 200f,
            screenY = 300f,
            pixelsPerPoint = scale,
            diameterPx = 120,
            render = true,
        )

        model.onAction(PdfViewerAction.Loupe(request))
        settle { model.state.value.loupe?.image != null }

        assertThat(model.state.value.loupe?.screenX).isEqualTo(200f)
        assertThat(document.renders.count { it.width == 120 && it.scale == scale * LOUPE_MAGNIFICATION }).isEqualTo(1)

        // A move too short to draw again only moves the loupe: the picture it shows is the one already drawn.
        model.onAction(PdfViewerAction.Loupe(request.copy(screenX = 201f, render = false)))
        advanceUntilIdle()
        assertThat(model.state.value.loupe?.screenX).isEqualTo(201f)
        assertThat(model.state.value.loupe?.image).isNotNull()
        assertThat(document.renders.count { it.width == 120 && it.scale == scale * LOUPE_MAGNIFICATION }).isEqualTo(1)

        model.onAction(PdfViewerAction.LoupeEnd)
        assertThat(model.state.value.loupe).isNull()
    }

    // --- Reading comfort, resume, passwords and outside files (M3 3.2) ----------------------------------------------------

    private fun externalViewModel(
        uri: String = "content://mail/1",
        externals: FakeExternals = FakeExternals(),
        engine: PdfEngine = FakeEngine(),
        library: ViewerLibrary = FakeLibrary(),
    ) = PdfViewerViewModel(
        ViewerSource.External(uri), library, externals, engine, noRecogniserFallback(), FakeFillSignLibrary(),
        TestDispatchers(scheduler = dispatcher.scheduler), FileAnnotationRecovery(kotlin.io.path.createTempDirectory("recovery").toFile()),
    )

    /** The screen point of a point on [page] at the current scroll, as the screen reports a touch there. */
    private fun PdfViewerViewModel.screenAt(page: Int, pointX: Float, pointY: Float): Pair<Float, Float> {
        val s = state.value
        val layout = checkNotNull(s.layout)
        val frame = checkNotNull(layout.frameOf(page))
        val scale = layout.pixelsPerPoint
        return Pair(frame.left + pointX * scale - s.scroll.x, frame.top + pointY * scale - s.scroll.y)
    }

    @Test
    fun a_library_document_opens_at_the_page_it_was_left_on_at_its_zoom() = runTest(dispatcher) {
        val library = FakeLibrary(reading = PdfReadingState(position = PdfReadingPosition(page = 1, pageFraction = 0f, zoom = 2f)))
        val model = viewModel(library = library)
        advanceUntilIdle()
        model.laidOut()

        assertThat(model.state.value.currentPage).isEqualTo(1)
        assertThat(model.state.value.zoom).isEqualTo(2f)
    }

    @Test
    fun the_place_is_saved_after_the_reader_settles_and_not_before_it_is_restored() = runTest(dispatcher) {
        val library = FakeLibrary(reading = PdfReadingState(position = PdfReadingPosition(page = 2)))
        val model = viewModel(library = library)
        advanceUntilIdle()
        // No viewport yet: the place is waiting to be put back, so nothing is saved.
        assertThat(library.savedPositions).isEmpty()

        model.laidOut()
        assertThat(library.savedPositions.lastOrNull()?.page).isEqualTo(2)
    }

    @Test
    fun a_remembered_password_opens_a_protected_document_without_asking() = runTest(dispatcher) {
        val library = FakeLibrary().apply { passwords["document:doc-1"] = "open-sesame" }
        val engine = FakeEngine(password = "open-sesame")
        val model = viewModel(engine = engine, library = library)
        advanceUntilIdle()

        assertThat(model.state.value.failure).isNull()
        assertThat(model.state.value.pageCount).isEqualTo(3)
        assertThat(engine.passwordsGiven).containsExactly("open-sesame")
    }

    @Test
    fun a_protected_document_asks_for_its_password_and_opens_with_the_one_typed() = runTest(dispatcher) {
        val library = FakeLibrary()
        val model = viewModel(engine = FakeEngine(password = "open-sesame"), library = library)
        advanceUntilIdle()
        assertThat(model.state.value.failure).isEqualTo(ViewerFailure.PASSWORD)
        assertThat(model.state.value.passwordPrompt).isEqualTo(PasswordPrompt(refused = false))

        model.onAction(PdfViewerAction.SubmitPassword("open-sesame", remember = false))
        advanceUntilIdle()

        assertThat(model.state.value.failure).isNull()
        assertThat(model.state.value.passwordPrompt).isNull()
        assertThat(model.state.value.pageCount).isEqualTo(3)
        assertThat(library.passwords).isEmpty()
    }

    @Test
    fun a_wrong_password_asks_again_and_says_it_was_refused() = runTest(dispatcher) {
        val model = viewModel(engine = FakeEngine(password = "open-sesame"))
        advanceUntilIdle()

        model.onAction(PdfViewerAction.SubmitPassword("guess", remember = false))
        advanceUntilIdle()

        assertThat(model.state.value.failure).isEqualTo(ViewerFailure.PASSWORD)
        assertThat(model.state.value.passwordPrompt).isEqualTo(PasswordPrompt(refused = true))
    }

    @Test
    fun a_password_asked_to_be_remembered_is_kept_for_the_document_only() = runTest(dispatcher) {
        val library = FakeLibrary()
        val model = viewModel(engine = FakeEngine(password = "open-sesame"), library = library)
        advanceUntilIdle()

        model.onAction(PdfViewerAction.SubmitPassword("open-sesame", remember = true))
        advanceUntilIdle()

        assertThat(library.passwords).containsExactly("document:doc-1", "open-sesame")
    }

    @Test
    fun an_empty_password_is_not_tried() = runTest(dispatcher) {
        val engine = FakeEngine(password = "open-sesame")
        val model = viewModel(engine = engine)
        advanceUntilIdle()

        model.onAction(PdfViewerAction.SubmitPassword("", remember = true))
        advanceUntilIdle()

        assertThat(engine.passwordsGiven).containsExactly(null)
        assertThat(model.state.value.failure).isEqualTo(ViewerFailure.PASSWORD)
    }

    @Test
    fun a_remembered_password_that_no_longer_opens_the_file_is_forgotten_and_asked_for() = runTest(dispatcher) {
        val library = FakeLibrary().apply { passwords["document:doc-1"] = "old" }
        val model = viewModel(engine = FakeEngine(password = "new"), library = library)
        advanceUntilIdle()

        assertThat(library.passwords).isEmpty()
        assertThat(model.state.value.failure).isEqualTo(ViewerFailure.PASSWORD)
    }

    @Test
    fun a_remembered_password_is_kept_when_the_file_cannot_be_read_for_another_reason() = runTest(dispatcher) {
        val library = FakeLibrary().apply { passwords["document:doc-1"] = "open-sesame" }
        val model = viewModel(engine = FakeEngine(refuse = PdfOpenFailure.UNREADABLE), library = library)
        advanceUntilIdle()

        // The password was not refused, so it is still remembered; the file is said to be unreadable, not asked for a password.
        assertThat(library.passwords).containsExactly("document:doc-1", "open-sesame")
        assertThat(model.state.value.failure).isEqualTo(ViewerFailure.UNREADABLE)
    }

    @Test
    fun a_refused_fill_save_then_leave_without_saving_closes_the_document_once_and_writes_nothing() = runTest(dispatcher) {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name")))
        val model = viewModel(engine = FakeEngine(document = pdf))
        advanceUntilIdle()
        model.onAction(PdfViewerAction.FillSign(FillSignAction.Activate(true)))
        model.onAction(PdfViewerAction.FillSign(FillSignAction.Focus(1)))
        model.onAction(PdfViewerAction.FillSign(FillSignAction.Draft("x")))
        advanceUntilIdle()
        pdf.failSaves = true

        val answers = mutableListOf<Boolean>()
        // The first Back tries the save: it is refused, so the screen stays and says so.
        model.onAction(PdfViewerAction.LeaveFillSign { answers += it })
        advanceUntilIdle()
        assertThat(answers).isEqualTo(listOf(false))
        assertThat(model.state.value.fillNotice).isEqualTo(FillNotice.NOT_SAVED)
        assertThat(model.state.value.fillLeaveOpen).isFalse()

        // The second Back asks what to do, with the sheet.
        model.onAction(PdfViewerAction.LeaveFillSign { answers += it })
        advanceUntilIdle()
        assertThat(answers).isEqualTo(listOf(false, false))
        assertThat(model.state.value.fillLeaveOpen).isTrue()

        // Leave without saving: the screen is told to go, the sheet closes, and the document is closed here, once.
        var left = 0
        model.onAction(PdfViewerAction.LeaveFillWithoutSaving { left++ })
        advanceUntilIdle()
        assertThat(left).isEqualTo(1)
        assertThat(model.state.value.fillLeaveOpen).isFalse()
        assertThat(pdf.closes).isEqualTo(1)

        // The screen goes. Saving is allowed again, so a save at teardown would be visible: none happens, and the document is not closed again.
        pdf.failSaves = false
        model.onCleared()
        advanceUntilIdle()
        assertThat(pdf.closes).isEqualTo(1)
        assertThat(pdf.saves).isEqualTo(0)
    }

    @Test
    fun a_long_press_selects_the_word_under_the_finger() = runTest(dispatcher) {
        val model = viewModel(engine = FakeEngine(FakeDocument(text = mapOf(0 to "hello world"))))
        advanceUntilIdle()
        model.laidOut()

        // Character 2 is the first "l": a point inside its box, on the first line.
        val (x, y) = model.screenAt(page = 0, pointX = 25f, pointY = 6f)
        model.onAction(PdfViewerAction.SelectAt(x, y))
        advanceUntilIdle()

        val selection = checkNotNull(model.state.value.selection)
        assertThat(selection.text).isEqualTo("hello")
        assertThat(selection.page).isEqualTo(0)
        assertThat(selection.rects).hasSize(1)
    }

    @Test
    fun a_long_press_on_a_space_selects_nothing() = runTest(dispatcher) {
        val model = viewModel(engine = FakeEngine(FakeDocument(text = mapOf(0 to "hello world"))))
        advanceUntilIdle()
        model.laidOut()

        // Character 5 is the space between the words.
        val (x, y) = model.screenAt(page = 0, pointX = 55f, pointY = 6f)
        model.onAction(PdfViewerAction.SelectAt(x, y))
        advanceUntilIdle()

        assertThat(model.state.value.selection).isNull()
    }

    @Test
    fun dragging_the_end_handle_snaps_to_the_end_of_the_word_under_it() = runTest(dispatcher) {
        val model = viewModel(engine = FakeEngine(FakeDocument(text = mapOf(0 to "hello world"))))
        advanceUntilIdle()
        model.laidOut()
        val (x, y) = model.screenAt(page = 0, pointX = 25f, pointY = 6f)
        model.onAction(PdfViewerAction.SelectAt(x, y))
        advanceUntilIdle()

        // The finger is on the "w" of "world", which is part way across the word: the selection takes the whole word.
        val (endX, endY) = model.screenAt(page = 0, pointX = 65f, pointY = 6f)
        model.onAction(PdfViewerAction.DragSelection(SelectionHandle.END, endX, endY))
        advanceUntilIdle()

        assertThat(model.state.value.selection?.text).isEqualTo("hello world")
    }

    @Test
    fun dragging_the_start_handle_past_the_end_collapses_onto_the_end() = runTest(dispatcher) {
        val model = viewModel(engine = FakeEngine(FakeDocument(text = mapOf(0 to "hello world"))))
        advanceUntilIdle()
        model.laidOut()
        val (x, y) = model.screenAt(page = 0, pointX = 25f, pointY = 6f)
        model.onAction(PdfViewerAction.SelectAt(x, y))
        advanceUntilIdle()

        // The start handle is dragged onto "world", past the end of "hello": it stops at the end, which is the "o".
        val (startX, startY) = model.screenAt(page = 0, pointX = 95f, pointY = 6f)
        model.onAction(PdfViewerAction.DragSelection(SelectionHandle.START, startX, startY))
        advanceUntilIdle()

        assertThat(model.state.value.selection?.text).isEqualTo("o")
    }

    @Test
    fun select_line_takes_the_whole_line_the_selection_starts_on() = runTest(dispatcher) {
        val model = viewModel(engine = FakeEngine(FakeDocument(text = mapOf(0 to "hello world"))))
        advanceUntilIdle()
        model.laidOut()
        val (x, y) = model.screenAt(page = 0, pointX = 25f, pointY = 6f)
        model.onAction(PdfViewerAction.SelectAt(x, y))
        advanceUntilIdle()

        model.onAction(PdfViewerAction.SelectLine)
        advanceUntilIdle()

        assertThat(model.state.value.selection?.text).isEqualTo("hello world")
    }

    @Test
    fun a_tap_clears_the_selection_and_leaves_the_chrome_alone() = runTest(dispatcher) {
        val model = viewModel(engine = FakeEngine(FakeDocument(text = mapOf(0 to "hello world"))))
        advanceUntilIdle()
        model.laidOut()
        val (x, y) = model.screenAt(page = 0, pointX = 25f, pointY = 6f)
        model.onAction(PdfViewerAction.SelectAt(x, y))
        advanceUntilIdle()

        model.onAction(PdfViewerAction.Tap(x, y))
        advanceUntilIdle()

        assertThat(model.state.value.selection).isNull()
        assertThat(model.state.value.chromeVisible).isTrue()
    }

    @Test
    fun clearing_the_selection_removes_it() = runTest(dispatcher) {
        val model = viewModel(engine = FakeEngine(FakeDocument(text = mapOf(0 to "hello world"))))
        advanceUntilIdle()
        model.laidOut()
        val (x, y) = model.screenAt(page = 0, pointX = 25f, pointY = 6f)
        model.onAction(PdfViewerAction.SelectAt(x, y))
        advanceUntilIdle()

        model.onAction(PdfViewerAction.ClearSelection)

        assertThat(model.state.value.selection).isNull()
    }

    @Test
    fun a_theme_is_kept_for_a_library_document() = runTest(dispatcher) {
        val library = FakeLibrary()
        val model = viewModel(library = library)
        advanceUntilIdle()

        model.onAction(PdfViewerAction.Theme(PdfReadingTheme.NIGHT))
        advanceUntilIdle()

        assertThat(model.state.value.theme).isEqualTo(PdfReadingTheme.NIGHT)
        assertThat(library.savedThemes).containsExactly(PdfReadingTheme.NIGHT)
    }

    @Test
    fun the_theme_a_library_document_was_left_in_is_the_one_it_opens_in() = runTest(dispatcher) {
        val model = viewModel(library = FakeLibrary(reading = PdfReadingState(theme = PdfReadingTheme.SEPIA)))
        advanceUntilIdle()

        assertThat(model.state.value.theme).isEqualTo(PdfReadingTheme.SEPIA)
    }

    @Test
    fun choosing_the_theme_already_shown_saves_nothing() = runTest(dispatcher) {
        val library = FakeLibrary()
        val model = viewModel(library = library)
        advanceUntilIdle()

        model.onAction(PdfViewerAction.Theme(PdfReadingTheme.PAPER))
        advanceUntilIdle()

        assertThat(library.savedThemes).isEmpty()
    }

    @Test
    fun keep_awake_is_kept_for_a_library_document() = runTest(dispatcher) {
        val library = FakeLibrary()
        val model = viewModel(library = library)
        advanceUntilIdle()

        model.onAction(PdfViewerAction.KeepAwake(true))
        advanceUntilIdle()

        assertThat(model.state.value.keepAwake).isTrue()
        assertThat(library.savedKeepAwake).containsExactly(true)
    }

    @Test
    fun an_outside_file_is_read_through_a_descriptor_that_is_closed_once_open() = runTest(dispatcher) {
        val externals = FakeExternals(names = mapOf("content://mail/1" to "Lease.pdf"))
        val engine = FakeEngine()
        val model = externalViewModel(externals = externals, engine = engine)
        advanceUntilIdle()

        assertThat(engine.sources.single()).isEqualTo(PdfSource.Descriptor(fd = 40))
        assertThat(externals.opened.single().closed).isTrue()
        assertThat(model.state.value.title).isEqualTo("Lease.pdf")
        assertThat(model.state.value.external).isTrue()
        assertThat(model.state.value.pageCount).isEqualTo(3)
    }

    @Test
    fun an_outside_file_is_put_on_the_recent_list_with_whether_its_grant_was_kept() = runTest(dispatcher) {
        val externals = FakeExternals(names = mapOf("content://mail/1" to "Lease.pdf"), grantKept = true)
        externalViewModel(externals = externals)
        advanceUntilIdle()

        assertThat(externals.recorded).containsExactly(Triple("content://mail/1", "Lease.pdf", true))
    }

    @Test
    fun an_outside_file_has_no_saved_place_and_saves_no_view_state() = runTest(dispatcher) {
        val library = FakeLibrary()
        val model = externalViewModel(library = library)
        advanceUntilIdle()
        model.laidOut()
        model.onAction(PdfViewerAction.GoTo(2))
        advanceUntilIdle()

        assertThat(library.savedPositions).isEmpty()
        assertThat(library.savedThemes).isEmpty()
    }

    @Test
    fun an_outside_file_that_cannot_be_read_says_so() = runTest(dispatcher) {
        val model = externalViewModel(externals = FakeExternals(available = false))
        advanceUntilIdle()

        // A file the app can no longer open is told apart from one that is not a PDF: the person opens it again from its app.
        assertThat(model.state.value.failure).isEqualTo(ViewerFailure.NO_ACCESS)
    }

    @Test
    fun an_outside_file_that_does_not_queue_says_why_until_it_is_dismissed() = runTest(dispatcher) {
        val model = externalViewModel(externals = FakeExternals(queued = false))
        advanceUntilIdle()

        model.onAction(PdfViewerAction.AddToLibrary)
        advanceUntilIdle()

        assertThat(model.state.value.addedToLibrary).isFalse()
        assertThat(model.state.value.addNotice).isEqualTo(AddToLibraryResult.NOT_QUEUED)

        model.onAction(PdfViewerAction.DismissAddNotice)
        assertThat(model.state.value.addNotice).isNull()
    }

    @Test
    fun an_outside_file_is_added_to_the_library_only_when_asked() = runTest(dispatcher) {
        val externals = FakeExternals()
        val model = externalViewModel(externals = externals)
        advanceUntilIdle()
        assertThat(externals.addedToLibrary).isEmpty()

        model.onAction(PdfViewerAction.AddToLibrary)
        advanceUntilIdle()

        assertThat(externals.addedToLibrary).containsExactly("content://mail/1")
        assertThat(model.state.value.addedToLibrary).isTrue()
    }

    @Test
    fun an_import_that_was_not_queued_is_not_shown_as_added() = runTest(dispatcher) {
        val model = externalViewModel(externals = FakeExternals(queued = false))
        advanceUntilIdle()

        model.onAction(PdfViewerAction.AddToLibrary)
        advanceUntilIdle()

        assertThat(model.state.value.addedToLibrary).isFalse()
    }

    @Test
    fun a_protected_outside_file_remembers_its_password_under_its_own_address() = runTest(dispatcher) {
        val library = FakeLibrary()
        val model = externalViewModel(engine = FakeEngine(password = "p"), library = library)
        advanceUntilIdle()
        assertThat(model.state.value.failure).isEqualTo(ViewerFailure.PASSWORD)

        model.onAction(PdfViewerAction.SubmitPassword("p", remember = true))
        advanceUntilIdle()

        assertThat(model.state.value.failure).isNull()
        assertThat(library.passwords).containsExactly("uri:content://mail/1", "p")
    }

    @Test
    fun a_library_document_is_read_from_its_file_path() = runTest(dispatcher) {
        val engine = FakeEngine()
        viewModel(engine = engine)
        advanceUntilIdle()

        assertThat(engine.sources.single()).isEqualTo(PdfSource.FilePath(File("contract.pdf")))
    }

    // --- The remember and forget flow for a password (M3 3.2, FR-VWR-007) --------------------------------------------------

    @Test
    fun a_password_remembered_on_one_visit_opens_the_next_visit_without_asking() = runTest(dispatcher) {
        val library = FakeLibrary()
        val engine = FakeEngine(password = "open-sesame")
        val first = viewModel(engine = engine, library = library)
        advanceUntilIdle()
        first.onAction(PdfViewerAction.SubmitPassword("open-sesame", remember = true))
        advanceUntilIdle()
        assertThat(first.state.value.passwordRemembered).isTrue()

        val next = viewModel(engine = engine, library = library)
        advanceUntilIdle()

        assertThat(next.state.value.failure).isNull()
        assertThat(next.state.value.pageCount).isEqualTo(3)
        assertThat(next.state.value.passwordRemembered).isTrue()
        assertThat(engine.passwordsGiven.last()).isEqualTo("open-sesame")
    }

    @Test
    fun a_password_typed_without_remembering_is_not_kept_and_the_next_visit_asks() = runTest(dispatcher) {
        val library = FakeLibrary()
        val engine = FakeEngine(password = "open-sesame")
        val first = viewModel(engine = engine, library = library)
        advanceUntilIdle()
        first.onAction(PdfViewerAction.SubmitPassword("open-sesame", remember = false))
        advanceUntilIdle()

        assertThat(first.state.value.passwordRemembered).isFalse()
        assertThat(library.passwords).isEmpty()
        val next = viewModel(engine = engine, library = library)
        advanceUntilIdle()
        assertThat(next.state.value.failure).isEqualTo(ViewerFailure.PASSWORD)
    }

    @Test
    fun forgetting_the_password_makes_the_next_visit_ask_again() = runTest(dispatcher) {
        val library = FakeLibrary().apply { passwords["document:doc-1"] = "open-sesame" }
        val engine = FakeEngine(password = "open-sesame")
        val first = viewModel(engine = engine, library = library)
        advanceUntilIdle()
        assertThat(first.state.value.passwordRemembered).isTrue()

        first.onAction(PdfViewerAction.ForgetPassword)
        advanceUntilIdle()

        assertThat(first.state.value.passwordRemembered).isFalse()
        assertThat(library.passwords).isEmpty()
        val next = viewModel(engine = engine, library = library)
        advanceUntilIdle()
        assertThat(next.state.value.failure).isEqualTo(ViewerFailure.PASSWORD)
        assertThat(next.state.value.passwordRemembered).isFalse()
    }

    @Test
    fun forgetting_leaves_the_password_of_another_file_alone() = runTest(dispatcher) {
        val library = FakeLibrary().apply { passwords["uri:content://mail/1"] = "other" }
        val model = viewModel(engine = FakeEngine(), library = library)
        advanceUntilIdle()

        model.onAction(PdfViewerAction.ForgetPassword)
        advanceUntilIdle()

        assertThat(library.passwords).containsExactly("uri:content://mail/1", "other")
    }

    private companion object {
        const val SETTLE_MS = 5_000L
        const val SETTLE_STEP_MS = 5L
    }
}
