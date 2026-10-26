// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.TrashFilter
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeTrashItemDao
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.trashOver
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

/**
 * Pages deleted from the document's selection go to Trash (Milestone R, Y1 + Y2): each is a Trash row named "Title, page N", the
 * Undo puts them back from there in their old places, and the handler the document feature contributes lists them under Pages.
 */
class DocumentPageTrashTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val items = FakeTrashItemDao()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private val handler by lazy { PageTrashHandler(repository) }
    private val trash by lazy { trashOver(repository, items = items, handlers = setOf(handler)) }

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
            repository.addPage(document.id, file.absolutePath, "h$index", "capture", pageId = id, width = 10, height = 10)
            id
        }
        return document.id to ids
    }

    private suspend fun TestScope.viewModelFor(id: DocumentId): DocumentViewModel {
        val viewModel = DocumentViewModel(
            id, repository, DocumentActions(repository, dispatchers), noOcr(), noFields(repository), noExtracted(),
            PageMoves(repository), noSeparators(), noCustomFields(), suggestionActionsOver(repository), trash,
        )
        backgroundScope.launch { viewModel.state.collect { } }
        yield()
        return viewModel
    }

    @Test
    fun deleted_pages_are_in_trash_by_name_and_undo_puts_them_back_in_place() = runTest {
        val (invoice, pages) = documentWith("Invoice March", 4)
        val viewModel = viewModelFor(invoice)
        viewModel.onAction(DocumentAction.ToggleSelection(pages[1]))
        viewModel.onAction(DocumentAction.ToggleSelection(pages[3]))

        viewModel.onAction(DocumentAction.DeleteSelected("%1\$s, page %2\$d"))
        yield()

        assertEquals(listOf(pages[0], pages[2]), repository.pages(invoice).map { it.id })
        assertEquals(listOf("Invoice March, page 2", "Invoice March, page 4"), items.snapshot.map { it.title }.sorted())
        assertEquals(setOf(TrashKinds.PAGE), items.snapshot.map { it.kind }.toSet())
        assertEquals(2, viewModel.lastDeletedCount())

        viewModel.onAction(DocumentAction.UndoDelete)
        yield()

        assertEquals(pages, repository.pages(invoice).map { it.id })
        assertEquals(0, items.snapshot.size)
    }

    @Test
    fun the_document_feature_lists_pages_under_pages() {
        assertEquals(TrashKinds.PAGE, handler.kind)
        assertEquals(TrashFilter.PAGES, handler.filter)
    }
}
