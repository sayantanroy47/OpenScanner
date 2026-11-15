// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pdfstructure.impl

import app.openscanner.core.domain.pdf.PdfStructureActions
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.PdfWriteResult
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.edit.PdfEditEngine
import app.openscanner.engine.pdf.edit.PdfEditor
import app.openscanner.engine.pdf.searchable.SearchableMode
import app.openscanner.engine.pdf.structure.OutlineEntry
import app.openscanner.engine.pdf.structure.PageLabelRange
import app.openscanner.engine.pdf.structure.PageLabelStyle
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import app.openscanner.engine.pdf.edit.PdfEditException
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The PDF structure ViewModel (M3 5.2): what loads, which edits are held until saved, and what each action reports. The file work
 * runs through the real [PdfStructureActions] over fake engines, and the saves are recorded by a fake editor rather than written.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PdfStructureViewModelTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val usable = PdfPageText(
        codePoints = "Readable text on the page.".codePoints().toArray(),
        boxes = FloatArray("Readable text on the page.".codePoints().count().toInt() * 4) { i ->
            when (i % 4) {
                0 -> 10f + (i / 4) * 5f
                1 -> 100f
                2 -> 15f + (i / 4) * 5f
                else -> 112f
            }
        },
    )

    private class FakeDocument(override val pageCount: Int, private val text: PdfPageText) : PdfDocument {
        override suspend fun pageSize(index: Int) = PdfSize(600f, 800f)
        override suspend fun pageLabel(index: Int) = (index + 1).toString()
        override suspend fun outline(): List<PdfOutlineItem> = emptyList()
        override suspend fun links(index: Int): List<PdfLink> = emptyList()
        override suspend fun renderTile(request: TileRequest): RenderedTile? = null
        override suspend fun pageText(index: Int): PdfPageText = text
        override suspend fun close() = Unit
    }

    private class FakePdfEngine(
        private val pages: Int,
        private val text: PdfPageText,
        private val unreadable: Boolean = false,
        /** The password the file needs, or null for an open file. */
        private val lockedWith: String? = null,
    ) : PdfEngine {
        val passwordsTried = mutableListOf<String?>()

        override suspend fun open(source: PdfSource, password: String?): PdfDocument {
            passwordsTried += password
            if (unreadable) throw PdfOpenException(PdfOpenFailure.UNREADABLE)
            if (lockedWith != null && password != lockedWith) {
                throw PdfOpenException(if (password == null) PdfOpenFailure.PASSWORD_REQUIRED else PdfOpenFailure.WRONG_PASSWORD)
            }
            return FakeDocument(pages, text)
        }
    }

    /** An editor that records what it was asked to write. Nothing reaches a file. */
    private open class RecordingEditor(override val pageCount: Int, private val labels: List<PageLabelRange>) : PdfEditor {
        val outlines = ArrayList<List<OutlineEntry>>()
        val labelWrites = ArrayList<List<PageLabelRange>>()
        var saved = false

        override suspend fun addTextLayer(index: Int, words: List<PdfWord>, size: PdfSize) = Unit
        override suspend fun replaceOutline(entries: List<OutlineEntry>) {
            outlines += entries
        }
        override suspend fun replacePageLabels(ranges: List<PageLabelRange>) {
            labelWrites += ranges
        }
        override suspend fun pageLabelRanges(): List<PageLabelRange> = labels
        override suspend fun saveIncrementally() {
            saved = true
        }
        override suspend fun close() = Unit
    }

    private class FakeEditEngine(val editor: RecordingEditor) : PdfEditEngine {
        override suspend fun open(file: File): PdfEditor = editor
    }

    private class FakeDocuments(private val file: File?) : PdfStructureDocuments {
        override suspend fun pdfFile(id: DocumentId): File? = file
    }

    private class NoRasterizer : DocumentRasterizer {
        override suspend fun pageCount(file: File): Int = 0
        override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? = null
    }

    private val noExporter = object : PdfExporter {
        override val engineVersion: String = "test"
        override suspend fun write(
            destination: String,
            title: String,
            pages: Sequence<PdfPageImage>,
            textFor: ((index: Int) -> List<PdfWord>)?,
            attachments: List<app.openscanner.engine.pdf.PdfAttachment>,
        ): PdfWriteResult = error("the exporter is not used here")
    }

    private fun viewModel(
        pages: Int,
        file: File? = folder.newFile("doc.pdf"),
        labels: List<PageLabelRange> = emptyList(),
        editor: RecordingEditor = RecordingEditor(pages, labels),
        text: PdfPageText = usable,
        unreadable: Boolean = false,
        documents: PdfStructureDocuments? = null,
        engine: FakePdfEngine = FakePdfEngine(pages, text, unreadable),
    ): Pair<PdfStructureViewModel, RecordingEditor> {
        val actions = PdfStructureActions(
            dispatchers = TestDispatchers(eager = true),
            pdfEngine = engine,
            editEngine = FakeEditEngine(editor),
            rasterizer = NoRasterizer(),
            exporter = noExporter,
            recognizers = RecognizerRegistry(emptyList()),
        )
        val model = PdfStructureViewModel(
            documentId = DocumentId("doc-1"),
            initialSection = PdfStructureSection.BOOKMARKS,
            documents = documents ?: FakeDocuments(file),
            actions = actions,
        )
        return model to editor
    }

    @Test
    fun a_loaded_document_reports_its_pages_and_its_current_labels() = runTest {
        val labels = listOf(PageLabelRange(0, PageLabelStyle.ROMAN_LOWER), PageLabelRange(2, PageLabelStyle.DECIMAL))
        val (model, _) = viewModel(pages = 4, labels = labels)

        val state = model.state.value
        assertThat(state.loading).isFalse()
        assertThat(state.pageCount).isEqualTo(4)
        assertThat(state.labelRanges).isEqualTo(labels)
        assertThat(state.autoBookmarksOffered).isFalse()
    }

    @Test
    fun a_protected_pdf_asks_for_its_password_and_opens_with_it() = runTest {
        val engine = FakePdfEngine(4, usable, lockedWith = "secret")
        val (model, _) = viewModel(pages = 4, engine = engine)

        assertThat(model.state.value.passwordRequired).isTrue()
        assertThat(model.state.value.wrongPassword).isFalse()
        assertThat(model.state.value.unreadable).isFalse()

        model.onAction(PdfStructureAction.Unlock("wrong"))
        assertThat(model.state.value.passwordRequired).isTrue()
        assertThat(model.state.value.wrongPassword).isTrue()

        model.onAction(PdfStructureAction.Unlock("secret"))
        assertThat(model.state.value.passwordRequired).isFalse()
        assertThat(model.state.value.loading).isFalse()
        assertThat(model.state.value.pageCount).isEqualTo(4)
        assertThat(engine.passwordsTried.last()).isEqualTo("secret")
    }

    @Test
    fun a_pdf_the_viewer_cannot_open_says_so_instead_of_failing() = runTest {
        val (model, _) = viewModel(pages = 4, unreadable = true)

        assertThat(model.state.value.loading).isFalse()
        assertThat(model.state.value.unreadable).isTrue()
        assertThat(model.state.value.pdfMissing).isFalse()
    }

    @Test
    fun a_document_with_no_pdf_file_says_so_and_nothing_loads() = runTest {
        val (model, _) = viewModel(pages = 4, file = null)

        assertThat(model.state.value.pdfMissing).isTrue()
        assertThat(model.state.value.pageCount).isEqualTo(0)
    }

    @Test
    fun a_bookmark_on_a_page_the_document_does_not_have_is_refused() = runTest {
        val (model, _) = viewModel(pages = 4)

        model.onAction(PdfStructureAction.AddBookmark("Missing", page = 9))

        assertThat(model.state.value.bookmarks).isEmpty()
        assertThat(model.state.value.message).isEqualTo(PdfStructureMessage.NO_PAGE)
    }

    @Test
    fun an_added_bookmark_is_held_until_it_is_saved() = runTest {
        val (model, editor) = viewModel(pages = 4)

        model.onAction(PdfStructureAction.AddBookmark("Chapter one", page = 1))

        assertThat(model.state.value.bookmarks.map { it.title }).containsExactly("Chapter one")
        assertThat(editor.outlines).isEmpty()
    }

    @Test
    fun an_edit_to_a_bookmark_is_applied_to_the_list_at_once() = runTest {
        val (model, _) = viewModel(pages = 4)
        model.onAction(PdfStructureAction.AddBookmark("First", page = 0))
        model.onAction(PdfStructureAction.AddBookmark("Second", page = 1))

        model.onAction(PdfStructureAction.EditBookmark(BookmarkEdit.Nest(1)))

        assertThat(model.state.value.bookmarks.map { it.depth }).containsExactly(0, 1).inOrder()
    }

    @Test
    fun saving_bookmarks_writes_the_list_and_reports_it() = runTest {
        val (model, editor) = viewModel(pages = 4)
        model.onAction(PdfStructureAction.AddBookmark("Chapter one", page = 2))

        model.onAction(PdfStructureAction.SaveBookmarks)

        assertThat(editor.outlines.single().map { it.title }).containsExactly("Chapter one")
        assertThat(editor.saved).isTrue()
        assertThat(model.state.value.message).isEqualTo(PdfStructureMessage.SAVED)
        assertThat(model.state.value.undoable).isTrue()
    }

    @Test
    fun saving_labels_writes_the_ranges_the_editor_was_given() = runTest {
        val (model, editor) = viewModel(pages = 6)
        model.onAction(PdfStructureAction.AddLabelRange(startPage = 2, style = PageLabelStyle.ALPHA_UPPER, prefix = "A-", firstNumber = 1))

        model.onAction(PdfStructureAction.SaveLabels)

        assertThat(editor.labelWrites.single().single().prefix).isEqualTo("A-")
        assertThat(model.state.value.message).isEqualTo(PdfStructureMessage.SAVED)
    }

    @Test
    fun a_label_range_past_the_last_page_is_refused_and_ranges_stay_in_page_order() = runTest {
        val (model, _) = viewModel(pages = 6)
        model.onAction(PdfStructureAction.AddLabelRange(startPage = 4, style = PageLabelStyle.DECIMAL, prefix = "", firstNumber = 1))
        model.onAction(PdfStructureAction.AddLabelRange(startPage = 1, style = PageLabelStyle.ROMAN_LOWER, prefix = "", firstNumber = 1))
        model.onAction(PdfStructureAction.AddLabelRange(startPage = 9, style = PageLabelStyle.DECIMAL, prefix = "", firstNumber = 1))

        assertThat(model.state.value.labelRanges.map { it.startPage }).containsExactly(1, 4).inOrder()
        assertThat(model.state.value.message).isEqualTo(PdfStructureMessage.NO_PAGE)
    }

    @Test
    fun generating_bookmarks_for_a_short_document_says_it_is_not_offered() = runTest {
        val (model, _) = viewModel(pages = 3)

        model.onAction(PdfStructureAction.GenerateBookmarks)

        assertThat(model.state.value.proposal).isNull()
        assertThat(model.state.value.message).isEqualTo(PdfStructureMessage.NOT_ELIGIBLE)
    }

    @Test
    fun a_proposal_is_only_used_when_the_person_says_so() = runTest {
        val (model, _) = viewModel(pages = 12)
        model.onAction(PdfStructureAction.GenerateBookmarks)
        assertThat(model.state.value.proposal).isNotNull()
        assertThat(model.state.value.bookmarks).isEmpty()

        model.onAction(PdfStructureAction.UseProposal)

        assertThat(model.state.value.proposal).isNull()
    }

    @Test
    fun a_discarded_proposal_leaves_the_bookmarks_alone() = runTest {
        val (model, _) = viewModel(pages = 12)
        model.onAction(PdfStructureAction.AddBookmark("Kept", page = 0))
        model.onAction(PdfStructureAction.GenerateBookmarks)

        model.onAction(PdfStructureAction.DiscardProposal)

        assertThat(model.state.value.proposal).isNull()
        assertThat(model.state.value.bookmarks.map { it.title }).containsExactly("Kept")
    }

    @Test
    fun undo_with_no_backup_says_there_is_nothing_to_undo() = runTest {
        val (model, _) = viewModel(pages = 4)

        model.onAction(PdfStructureAction.UndoLastChange)

        assertThat(model.state.value.message).isEqualTo(PdfStructureMessage.NOTHING_TO_UNDO)
    }

    @Test
    fun making_a_document_searchable_without_a_recogniser_reports_a_failure() = runTest {
        val (model, _) = viewModel(pages = 2, text = PdfPageText.EMPTY)
        model.onAction(PdfStructureAction.SetMode(SearchableMode.SKIP_PAGES_WITH_TEXT))

        model.onAction(PdfStructureAction.StartSearchable)

        assertThat(model.state.value.searchable).isEqualTo(app.openscanner.core.domain.pdf.SearchableResult.Failed("ocr_unavailable"))
        // Named as the missing recogniser it is, not as a generic failure (R4).
        assertThat(model.state.value.message).isEqualTo(PdfStructureMessage.NO_OCR)
        assertThat(model.state.value.progress).isNull()
    }

    @Test
    fun a_library_that_cannot_give_the_file_says_the_pdf_cannot_be_read_and_does_not_throw() = runTest {
        val throwing = object : PdfStructureDocuments {
            override suspend fun pdfFile(id: DocumentId): File? = throw IllegalStateException("library closed")
        }
        val (model, _) = viewModel(pages = 4, documents = throwing)

        assertThat(model.state.value.loading).isFalse()
        assertThat(model.state.value.unreadable).isTrue()
        assertThat(model.state.value.pdfMissing).isFalse()
    }

    @Test
    fun a_file_lookup_that_throws_during_an_action_is_reported_as_a_failure() = runTest {
        val file = folder.newFile("flaky.pdf")
        var lookups = 0
        val flaky = object : PdfStructureDocuments {
            override suspend fun pdfFile(id: DocumentId): File? {
                lookups++
                if (lookups > 1) throw IllegalStateException("library closed")
                return file
            }
        }
        val (model, editor) = viewModel(pages = 4, documents = flaky)
        model.onAction(PdfStructureAction.AddBookmark("Chapter", page = 0))

        model.onAction(PdfStructureAction.SaveBookmarks)

        assertThat(model.state.value.message).isEqualTo(PdfStructureMessage.FAILED)
        assertThat(editor.saved).isFalse()
    }

    @Test
    fun a_first_page_number_below_one_is_named_as_a_number_not_as_a_page() = runTest {
        val (model, _) = viewModel(pages = 6)

        model.onAction(PdfStructureAction.AddLabelRange(startPage = 1, style = PageLabelStyle.DECIMAL, prefix = "", firstNumber = 0))

        assertThat(model.state.value.labelRanges).isEmpty()
        assertThat(model.state.value.message).isEqualTo(PdfStructureMessage.BAD_NUMBER)
    }

    @Test
    fun stopping_when_no_read_is_running_changes_nothing() = runTest {
        val (model, editor) = viewModel(pages = 4)

        model.onAction(PdfStructureAction.StopSearchable)

        assertThat(model.state.value.message).isNull()
        assertThat(model.state.value.searchable).isNull()
        assertThat(editor.saved).isFalse()
    }

    @Test
    fun a_sidecar_choice_toggles_on_and_off() = runTest {
        val (model, _) = viewModel(pages = 2)

        model.onAction(PdfStructureAction.ToggleSidecar(app.openscanner.core.domain.pdf.SidecarFormat.TXT))
        assertThat(model.state.value.sidecars).containsExactly(app.openscanner.core.domain.pdf.SidecarFormat.TXT)

        model.onAction(PdfStructureAction.ToggleSidecar(app.openscanner.core.domain.pdf.SidecarFormat.TXT))
        assertThat(model.state.value.sidecars).isEmpty()
    }

    @Test
    fun selecting_a_section_clears_the_last_message() = runTest {
        val (model, _) = viewModel(pages = 4)
        model.onAction(PdfStructureAction.AddBookmark("Missing", page = 9))

        model.onAction(PdfStructureAction.SelectSection(PdfStructureSection.LABELS))

        assertThat(model.state.value.section).isEqualTo(PdfStructureSection.LABELS)
        assertThat(model.state.value.message).isNull()
    }

    @Test
    fun a_failed_edit_is_reported_and_leaves_the_editor_unsaved() = runTest {
        val failing = object : RecordingEditor(4, emptyList()) {
            override suspend fun replaceOutline(entries: List<OutlineEntry>) {
                throw PdfEditException("write failed")
            }
        }
        val (model, _) = viewModel(pages = 4, editor = failing)
        model.onAction(PdfStructureAction.AddBookmark("Chapter", page = 0))

        model.onAction(PdfStructureAction.SaveBookmarks)

        assertThat(model.state.value.message).isEqualTo(PdfStructureMessage.FAILED)
        assertThat(failing.saved).isFalse()
    }

    private class RecordingDocuments(private val file: File) : PdfStructureDocuments {
        val changes = ArrayList<Pair<DocumentId, Int>>()
        override suspend fun pdfFile(id: DocumentId): File? = file
        override suspend fun fileChanged(id: DocumentId, pageCount: Int) {
            changes += id to pageCount
        }
    }

    @Test
    fun a_saved_bookmark_list_tells_the_library_the_file_changed() = runTest {
        val recording = RecordingDocuments(folder.newFile("recorded.pdf"))
        val (model, _) = viewModel(pages = 4, documents = recording)
        model.onAction(PdfStructureAction.AddBookmark("Chapter one", page = 2))

        model.onAction(PdfStructureAction.SaveBookmarks)

        assertThat(recording.changes).containsExactly(DocumentId("doc-1") to 4)
    }

    @Test
    fun a_failed_save_does_not_tell_the_library_anything_changed() = runTest {
        val recording = RecordingDocuments(folder.newFile("recorded.pdf"))
        val failing = object : RecordingEditor(4, emptyList()) {
            override suspend fun replaceOutline(entries: List<OutlineEntry>) {
                throw PdfEditException("write failed")
            }
        }
        val (model, _) = viewModel(pages = 4, editor = failing, documents = recording)
        model.onAction(PdfStructureAction.AddBookmark("Chapter", page = 0))

        model.onAction(PdfStructureAction.SaveBookmarks)

        assertThat(recording.changes).isEmpty()
    }

    @Test
    fun a_restored_bookmark_draft_comes_back_as_unsaved_edits_and_is_not_written() = runTest {
        val (model, editor) = viewModel(pages = 4)

        model.onAction(PdfStructureAction.RestoreDraft(listOf(OutlineEntry("Kept", 1, 0)), null))

        assertThat(model.state.value.bookmarks.map { it.title }).containsExactly("Kept")
        assertThat(model.state.value.bookmarksDirty).isTrue()
        assertThat(editor.outlines).isEmpty()
    }

    @Test
    fun a_restored_label_draft_is_unsaved_until_it_is_saved() = runTest {
        val (model, editor) = viewModel(pages = 6)

        model.onAction(PdfStructureAction.RestoreDraft(null, listOf(PageLabelRange(2, PageLabelStyle.DECIMAL))))

        assertThat(model.state.value.labelRanges.map { it.startPage }).containsExactly(2)
        assertThat(model.state.value.labelsDirty).isTrue()
        assertThat(editor.labelWrites).isEmpty()
    }

    @Test
    fun a_draft_text_decodes_to_the_edits_it_was_written_from_and_no_text_means_no_draft() {
        val bookmarks = listOf(OutlineEntry("Part A", 0, 0), OutlineEntry("Sub", 3, 1))
        val labels = listOf(PageLabelRange(0, PageLabelStyle.ROMAN_LOWER, "F-", 2), PageLabelRange(4, PageLabelStyle.NONE))

        assertThat(decodeBookmarkDraft(encodeBookmarkDraft(bookmarks))).isEqualTo(bookmarks)
        assertThat(decodeLabelDraft(encodeLabelDraft(labels))).isEqualTo(labels)
        assertThat(decodeBookmarkDraft(encodeBookmarkDraft(emptyList()))).isEmpty()
        assertThat(decodeBookmarkDraft("")).isNull()
        assertThat(decodeLabelDraft("")).isNull()
    }
}
