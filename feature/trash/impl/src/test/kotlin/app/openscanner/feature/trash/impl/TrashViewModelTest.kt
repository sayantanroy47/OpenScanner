// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.trash.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.trash.TrashEntry
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.database.TrashItemDao
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.TrashFilter
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeTrashItemDao
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.trashOver
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.IOException

/**
 * The one Trash screen's state (Milestone R, Y2): loading until the first read, one list with its filters, Put back at once (a
 * document's with Undo), and the only two questions in the app for things that can come back, Delete forever and Empty Trash.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrashViewModelTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val db = FakeDocumentStore()
    private val items = FakeTrashItemDao()
    private val repository by lazy { DocumentRepository(db.documents, db.pages, db.versions, temp.store, dispatchers) }
    private val trash by lazy { trashOver(repository, items = items) }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private suspend fun trashedDocument(title: String, pages: Int = 2): DocumentId {
        val document = repository.create(title = title)
        repeat(pages) { index ->
            val page = Ids.page()
            val original = temp.store.originalFile(document.id, page).apply {
                parentFile?.mkdirs()
                writeText("$title $index")
            }
            repository.addPage(document.id, original.absolutePath, "h$index", "capture", pageId = page)
        }
        repository.trash(document.id)
        return document.id
    }

    private fun kotlinx.coroutines.test.TestScope.watched(): TrashViewModel {
        val viewModel = TrashViewModel(trash)
        backgroundScope.launch { viewModel.state.collect { } }
        return viewModel
    }

    @Test
    fun `the screen is loading until the first read, and never empty before it`() = runTest {
        val viewModel = TrashViewModel(trash)
        assertThat(viewModel.state.value.loading).isTrue()

        backgroundScope.launch { viewModel.state.collect { } }
        yield()

        assertThat(viewModel.state.value.loading).isFalse()
        assertThat(viewModel.state.value.entries).isEmpty()
    }

    @Test
    fun `documents and other things are one list, and a filter narrows it`() = runTest {
        trashedDocument("Tenancy letter")
        trash.add(TrashKinds.RULE, ownerRef = "r1", title = "Receipts to Money", payload = "{}")
        val viewModel = watched()
        yield()

        assertThat(viewModel.state.value.entries.map { it.title }).containsExactly("Tenancy letter", "Receipts to Money")
        viewModel.onAction(TrashAction.SetFilter(TrashFilter.DOCUMENTS))
        assertThat(viewModel.state.value.shown.map { it.title }).containsExactly("Tenancy letter")
        assertThat(viewModel.state.value.counts[TrashFilter.OTHER]).isEqualTo(1)
    }

    @Test
    fun `a document put back is back at once, and its notice offers to send it to Trash again`() = runTest {
        val letter = trashedDocument("Tenancy letter")
        val viewModel = watched()
        yield()
        val key = viewModel.state.value.entries.single().key

        viewModel.onAction(TrashAction.PutBack(key))
        yield()

        assertThat(repository.document(letter)!!.isTrashed).isFalse()
        val notice = viewModel.state.value.notice!!
        assertThat(notice.kind).isEqualTo(TrashNotice.Kind.PUT_BACK)
        assertThat(notice.undoDocument).isEqualTo(letter)
        viewModel.onAction(TrashAction.UndoPutBack(letter))
        yield()
        assertThat(repository.document(letter)!!.isTrashed).isTrue()
    }

    @Test
    fun `delete forever asks first, and goes only on the danger button`() = runTest {
        val letter = trashedDocument("Tenancy letter")
        val viewModel = watched()
        yield()
        val entry = viewModel.state.value.entries.single()

        viewModel.onAction(TrashAction.AskDeleteForever(entry.key))
        val asked = viewModel.state.value.confirm as TrashConfirm.DeleteForever
        assertThat((asked.entry as TrashEntry.DocumentEntry).document.pageCount).isEqualTo(2)
        viewModel.onAction(TrashAction.Dismiss)
        assertThat(viewModel.state.value.confirm).isNull()
        assertThat(repository.document(letter)).isNotNull()

        viewModel.onAction(TrashAction.AskDeleteForever(entry.key))
        viewModel.onAction(TrashAction.Confirm)
        yield()

        assertThat(viewModel.state.value.confirm).isNull()
        assertThat(repository.document(letter)).isNull()
        assertThat(viewModel.state.value.notice!!.kind).isEqualTo(TrashNotice.Kind.DELETED_FOREVER)
    }

    @Test
    fun `empty Trash asks only when there is something to empty, then empties both stores`() = runTest {
        val viewModel = watched()
        yield()
        viewModel.onAction(TrashAction.AskEmpty)
        assertThat(viewModel.state.value.confirm).isNull()

        trashedDocument("Tenancy letter")
        trash.add(TrashKinds.RULE, ownerRef = "r1", title = "Receipts to Money", payload = "{}")
        yield()
        viewModel.onAction(TrashAction.AskEmpty)
        assertThat(viewModel.state.value.confirm).isEqualTo(TrashConfirm.Empty)
        viewModel.onAction(TrashAction.Confirm)
        yield()

        assertThat(viewModel.state.value.entries).isEmpty()
        assertThat(items.snapshot).isEmpty()
        assertThat(viewModel.state.value.notice!!.count).isEqualTo(2)
    }

    @Test
    fun `a thing no handler can put back says so and stays`() = runTest {
        trash.add(TrashKinds.RULE, ownerRef = "r1", title = "Receipts to Money", payload = "{}")
        val viewModel = watched()
        yield()
        val entry = viewModel.state.value.entries.single() as TrashEntry.ItemEntry
        assertThat(entry.canPutBack).isFalse()

        viewModel.onAction(TrashAction.PutBack(entry.key))
        yield()

        assertThat(viewModel.state.value.notice!!.kind).isEqualTo(TrashNotice.Kind.PUT_BACK_FAILED)
        assertThat(viewModel.state.value.entries).hasSize(1)
    }

    @Test
    fun `a delete forever the store refuses says so, keeps the row listed, and the screen carries on`() = runTest {
        trash.add(TrashKinds.RULE, ownerRef = "r1", title = "Receipts to Money", payload = "{}")
        val refusing = object : TrashItemDao by items {
            override suspend fun delete(id: String): Int = throw IOException("No space left on device")
        }
        val viewModel = TrashViewModel(TrashRepository(refusing, repository, emptySet(), dispatchers, now = { 1_000L }))
        backgroundScope.launch { viewModel.state.collect { } }
        yield()
        val entry = viewModel.state.value.entries.single()

        viewModel.onAction(TrashAction.AskDeleteForever(entry.key))
        viewModel.onAction(TrashAction.Confirm)
        yield()

        assertThat(viewModel.state.value.notice!!.kind).isEqualTo(TrashNotice.Kind.DELETE_FAILED)
        assertThat(viewModel.state.value.entries).hasSize(1)
    }

    @Test
    fun `an empty Trash that fails part-way says how many went, not that nothing did`() = runTest {
        trashedDocument("Tenancy letter")
        trash.add(TrashKinds.RULE, ownerRef = "r1", title = "Receipts to Money", payload = "{}")
        // The document goes first; the delete of the rule's row then fails, so the empty stops with one thing removed.
        val refusing = object : TrashItemDao by items {
            override suspend fun delete(id: String): Int = throw IOException("No space left on device")
        }
        val viewModel = TrashViewModel(TrashRepository(refusing, repository, emptySet(), dispatchers, now = { 1_000L }))
        backgroundScope.launch { viewModel.state.collect { } }
        yield()

        viewModel.onAction(TrashAction.AskEmpty)
        viewModel.onAction(TrashAction.Confirm)
        yield()

        assertThat(viewModel.state.value.notice!!.kind).isEqualTo(TrashNotice.Kind.EMPTIED)
        assertThat(viewModel.state.value.notice!!.count).isEqualTo(1)
        assertThat(viewModel.state.value.entries).hasSize(1)
    }
}
