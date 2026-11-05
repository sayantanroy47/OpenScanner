// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.testing.trashOver
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** M1 1.18-03: the document screen's selection moves, splits, merges and stitches, and says so with a way back. */
class DocumentMovesViewModelTest {
    private companion object {
        /** The split-off document's title format, as the screen's string resource gives it. */
        const val SPLIT_TITLE = "%1\$s (2)"
    }

    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }

    @Before
    fun main() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun resetMain() {
        Dispatchers.resetMain()
    }

    private suspend fun documentWith(title: String, count: Int): Pair<DocumentId, List<PageId>> {
        val document = repository.create(title = title)
        val ids = (0 until count).map { index ->
            val id = Ids.page()
            val file = temp.store.originalFile(document.id, id).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(index.toByte()))
            }
            repository.addPage(
                document.id, file.absolutePath, "h$index", "capture", pageId = id, width = 10, height = 10,
            )
            id
        }
        return document.id to ids
    }

    private suspend fun TestScope.viewModelFor(id: DocumentId): DocumentViewModel {
        val viewModel = DocumentViewModel(
            id, repository, DocumentActions(repository, dispatchers), noOcr(), noFields(repository), noExtracted(),
            PageMoves(repository), noSeparators(), noCustomFields(), suggestionActionsOver(repository), trashOver(repository),
        )
        backgroundScope.launch { viewModel.state.collect { } }
        yield()
        return viewModel
    }

    @Test
    fun the_picker_lists_the_other_documents_and_picking_one_moves_the_selected_pages_with_an_undo() = runTest {
        val (a, pa) = documentWith("A", 3)
        val (b, _) = documentWith("B", 1)
        val viewModel = viewModelFor(a)
        viewModel.onAction(DocumentAction.ToggleSelection(pa[0]))
        viewModel.onAction(DocumentAction.ToggleSelection(pa[1]))

        viewModel.onAction(DocumentAction.ShowMove())
        assertEquals(MoveSheet.PAGES, viewModel.state.value.moveSheet)
        assertEquals(listOf(b), viewModel.state.value.moveTargets.map { it.id })

        viewModel.onAction(DocumentAction.MoveSelected(b, SPLIT_TITLE))

        assertNull(viewModel.state.value.moveSheet)
        assertTrue(viewModel.state.value.selected.isEmpty())
        val notice = assertNotNull(viewModel.state.value.notice)
        assertEquals(MoveNotice.Kind.MOVED, notice.kind)
        assertEquals(2, notice.pages)
        assertEquals(listOf(pa[2]), repository.pages(a).map { it.id })
        notice.undo!!.invoke()
        assertEquals(listOf(pa[0], pa[1], pa[2]), repository.pages(a).map { it.id })
    }

    @Test
    fun choosing_new_document_splits_the_selection_off() = runTest {
        val (a, pa) = documentWith("Long", 4)
        val viewModel = viewModelFor(a)
        viewModel.onAction(DocumentAction.ToggleSelection(pa[2]))
        viewModel.onAction(DocumentAction.ToggleSelection(pa[3]))

        viewModel.onAction(DocumentAction.ShowMove())
        viewModel.onAction(DocumentAction.MoveSelected(null, SPLIT_TITLE))

        assertEquals(MoveNotice.Kind.SPLIT, viewModel.state.value.notice!!.kind)
        assertEquals(listOf(pa[0], pa[1]), repository.pages(a).map { it.id })
    }

    @Test
    fun a_merge_moves_the_whole_document_and_it_can_be_taken_back() = runTest {
        val (a, pa) = documentWith("A", 2)
        val (b, pb) = documentWith("B", 1)
        val viewModel = viewModelFor(a)

        viewModel.onAction(DocumentAction.ShowMove(merge = true))
        assertEquals(MoveSheet.MERGE, viewModel.state.value.moveSheet)
        viewModel.onAction(DocumentAction.MergeInto(b))

        assertEquals(MoveNotice.Kind.MERGED, viewModel.state.value.notice!!.kind)
        assertEquals(listOf(pb[0], pa[0], pa[1]), repository.pages(b).map { it.id })
        viewModel.state.value.notice!!.undo!!.invoke()
        assertEquals(listOf(pa[0], pa[1]), repository.pages(a).map { it.id })
    }

    @Test
    fun a_stitch_that_cannot_be_made_says_why_and_keeps_the_selection() = runTest {
        // No codec is wired in this test, so the pieces cannot be joined: the screen reports it and leaves everything alone.
        val (a, pa) = documentWith("Roll", 2)
        val viewModel = viewModelFor(a)
        viewModel.onAction(DocumentAction.ToggleSelection(pa[0]))
        viewModel.onAction(DocumentAction.ToggleSelection(pa[1]))

        viewModel.onAction(DocumentAction.StitchSelected)

        assertEquals(MoveNotice.Kind.STITCH_FAILED, viewModel.state.value.notice!!.kind)
        assertEquals(2, viewModel.state.value.selected.size)
        assertEquals(listOf(pa[0], pa[1]), repository.pages(a).map { it.id })
    }

    @Test
    fun removing_glare_that_cannot_be_done_says_so_and_keeps_the_selection() = runTest {
        // No codec is wired in this test, so the shots cannot be read: the screen reports it and leaves everything alone.
        val (a, pa) = documentWith("Print", 3)
        val viewModel = viewModelFor(a)
        pa.forEach { viewModel.onAction(DocumentAction.ToggleSelection(it)) }

        viewModel.onAction(DocumentAction.RemoveGlareSelected)

        assertEquals(MoveNotice.Kind.GLARE_FAILED, viewModel.state.value.notice!!.kind)
        assertEquals(3, viewModel.state.value.selected.size)
        assertTrue(!viewModel.state.value.fusing)
        assertEquals(pa, repository.pages(a).map { it.id })
    }

    @Test
    fun the_notice_is_said_once() = runTest {
        val (a, pa) = documentWith("A", 2)
        val viewModel = viewModelFor(a)
        viewModel.onAction(DocumentAction.ToggleSelection(pa[0]))
        viewModel.onAction(DocumentAction.StitchSelected)
        assertNotNull(viewModel.state.value.notice)

        viewModel.onAction(DocumentAction.NoticeShown)

        assertNull(viewModel.state.value.notice)
    }

    @Test
    fun reset_edits_on_the_selected_pages_is_one_undo_and_says_so() = runTest {
        val (a, pa) = documentWith("A", 2)
        val viewModel = viewModelFor(a)
        viewModel.onAction(DocumentAction.ToggleSelection(pa[0]))
        viewModel.onAction(DocumentAction.ToggleSelection(pa[1]))

        viewModel.onAction(DocumentAction.ResetPages(listOf(pa[0], pa[1])))

        val notice = assertNotNull(viewModel.state.value.notice)
        assertEquals(MoveNotice.Kind.RESET, notice.kind)
        assertEquals(2, notice.pages)
        assertTrue(assertNotNull(notice.undo).invoke().isSuccess)
    }

    @Test
    fun a_page_moved_in_its_document_is_said_once_and_its_undo_puts_it_back() = runTest {
        val (a, pa) = documentWith("A", 3)
        val viewModel = viewModelFor(a)

        viewModel.onAction(DocumentAction.MovePage(pa[0], 1))

        assertEquals(listOf(pa[1], pa[0], pa[2]), repository.pages(a).map { it.id })
        val notice = assertNotNull(viewModel.state.value.notice)
        assertEquals(MoveNotice.Kind.PAGE_MOVED, notice.kind)
        assertTrue(assertNotNull(notice.undo).invoke().isSuccess)
        assertEquals(listOf(pa[0], pa[1], pa[2]), repository.pages(a).map { it.id })
    }

    @Test
    fun a_page_moved_past_the_end_changes_nothing_and_offers_no_undo() = runTest {
        val (a, pa) = documentWith("A", 2)
        val viewModel = viewModelFor(a)

        viewModel.onAction(DocumentAction.MovePage(pa[1], 1))

        assertEquals(listOf(pa[0], pa[1]), repository.pages(a).map { it.id })
        assertNull(viewModel.state.value.notice)
    }

    @Test
    fun a_name_that_is_blank_is_not_saved_and_the_person_is_told() = runTest {
        val (a, _) = documentWith("Old name", 1)
        val viewModel = viewModelFor(a)
        // The sheet offers Done only for a name with text, so a blank name reaches the view model only from a path that bypasses it.
        viewModel.onAction(DocumentAction.Rename("   "))

        assertEquals("Old name", repository.document(a)?.title)
        assertEquals(MoveNotice.Kind.RENAME_FAILED, viewModel.state.value.notice?.kind)
    }
}
