// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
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

/** M1 1.18-03: choosing documents in the library, and merging or trashing them together, each with a way back. */
class LibrarySelectionTest {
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

    private suspend fun document(title: String, pages: Int): DocumentId {
        val document = repository.create(title = title)
        repeat(pages) { index ->
            val id = Ids.page()
            val file = temp.store.originalFile(document.id, id).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(index.toByte()))
            }
            repository.addPage(
                document.id, file.absolutePath, "h$index", "capture", pageId = id, width = 10, height = 10,
            )
        }
        return document.id
    }

    private suspend fun TestScope.viewModel(): LibraryViewModel {
        val viewModel = LibraryViewModel(repository, DocumentActions(repository, dispatchers), PageMoves(repository))
        backgroundScope.launch { viewModel.state.collect { } }
        yield()
        return viewModel
    }

    @Test
    fun documents_merge_into_the_first_chosen_in_the_order_chosen_and_the_merge_can_be_undone() = runTest {
        val a = document("A", 1)
        val b = document("B", 2)
        val c = document("C", 1)
        val viewModel = viewModel()

        listOf(c, a, b).forEach { viewModel.onAction(LibraryAction.ToggleSelected(it)) }
        yield()
        assertThat(viewModel.state.value.selected).containsExactly(c, a, b).inOrder()

        viewModel.onAction(LibraryAction.MergeSelected)
        yield()

        assertThat(repository.pages(c)).hasSize(4)
        assertThat(repository.document(a)!!.isTrashed).isTrue()
        assertThat(viewModel.state.value.selected).isEmpty()
        assertThat(viewModel.state.value.justMerged).isEqualTo(3)

        // As the screen does it: the notice is dismissed as soon as the snackbar is up, and Undo is tapped afterwards.
        viewModel.onAction(LibraryAction.DismissMerge)
        yield()
        viewModel.onAction(LibraryAction.UndoMerge)
        yield()

        assertThat(repository.pages(c)).hasSize(1)
        assertThat(repository.pages(a)).hasSize(1)
        assertThat(repository.pages(b)).hasSize(2)
    }

    @Test
    fun choosing_again_takes_a_document_out_and_trashing_the_choice_has_one_undo() = runTest {
        val a = document("A", 1)
        val b = document("B", 1)
        val viewModel = viewModel()

        viewModel.onAction(LibraryAction.ToggleSelected(a))
        viewModel.onAction(LibraryAction.ToggleSelected(b))
        viewModel.onAction(LibraryAction.ToggleSelected(a))
        yield()
        assertThat(viewModel.state.value.selected).containsExactly(b)

        viewModel.onAction(LibraryAction.ToggleSelected(a))
        viewModel.onAction(LibraryAction.TrashSelected)
        yield()
        assertThat(viewModel.state.value.lastTrashedCount).isEqualTo(2)

        // The snackbar keeps the ids; the state is dismissed before the person taps Undo.
        val ids = viewModel.state.value.lastTrashedIds
        viewModel.onAction(LibraryAction.DismissUndo)
        yield()
        viewModel.onAction(LibraryAction.UndoTrash(ids))
        yield()
        assertThat(repository.document(a)!!.isTrashed).isFalse()
        assertThat(repository.document(b)!!.isTrashed).isFalse()
    }
}
