// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.viewer.PdfAttachment
import app.openscanner.engine.pdf.viewer.PdfSource
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Adding and removing a document's embedded files (FR-VWR-014), at the document seam: the engine hands out fake PDFs whose embedded
 * files change as the edit makes them, and the library is a fake that records the snapshot, the copy and the replacement. Each test
 * checks the order of the steps, and that a failure at any step leaves the original as it was. Written, not run.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ViewerToolsEditTest {
    private val id = DocumentId("edit-fixture")
    private val copy = File("edit-copy.pdf")
    private val original = File("fixture.pdf")
    private val a = PdfAttachment(index = 0, name = "a.txt", mimeType = "text/plain", size = 5L)
    private val b = PdfAttachment(index = 1, name = "b.txt", mimeType = "text/plain", size = 5L)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun library(): FakeViewerLibrary = FakeViewerLibrary(file = original).apply { copyOnEdit = copy }

    /** The model opens the original first (the base), then the copy for the edit (the editor), then the file again (reopened). */
    private fun model(
        library: FakeViewerLibrary,
        base: FakeEditableDocument,
        editor: FakeEditableDocument,
        reopened: FakeEditableDocument,
        openTool: Boolean = true,
    ): Pair<ViewerToolsViewModel, FakeEditEngine> {
        val engine = FakeEditEngine(base, editor, reopened)
        val model = ViewerToolsViewModel(id, library, engine, TestDispatchers(eager = true))
        // A tool sheet is open for these tests, so the copy is opened for it, as it is on the screen.
        if (openTool) model.toolOpened()
        return model to engine
    }

    private fun newFile(name: String) = NewAttachment(name, "text/plain", "hello".toByteArray(Charsets.UTF_8))

    @Test
    fun adding_a_file_saves_the_copy_and_replaces_the_original_with_it() = runBlocking {
        val library = library()
        val (model, engine) = model(
            library,
            base = FakeEditableDocument(mutableListOf(a)),
            editor = FakeEditableDocument(mutableListOf(a)),
            reopened = FakeEditableDocument(mutableListOf(a, b)),
        )

        val saved = model.editAttachments(listOf(newFile("b.txt")), emptySet())

        assertThat(saved).isTrue()
        assertThat(library.snapshots).containsExactly(ViewerToolsViewModel.SNAPSHOT_REASON_ATTACHMENTS)
        assertThat(library.replacements).containsExactly(copy to FakeEditableDocument.PAGES)
        assertThat(library.discarded).isEmpty()
        assertThat(engine.opened.map { (it as PdfSource.FilePath).path })
            .containsExactly(original, copy, original).inOrder()
        assertThat(model.state.value.attachments.map { it.name }).containsExactly("a.txt", "b.txt").inOrder()
        assertThat(model.state.value.editing).isFalse()
        assertThat(model.state.value.editFailed).isFalse()
    }

    @Test
    fun the_editor_adds_then_saves_then_is_closed_in_that_order() = runBlocking {
        val editor = FakeEditableDocument(mutableListOf(a))
        val (model, _) = model(
            library(),
            base = FakeEditableDocument(mutableListOf(a)),
            editor = editor,
            reopened = FakeEditableDocument(mutableListOf(a, b)),
        )

        model.editAttachments(listOf(newFile("b.txt")), emptySet())

        assertThat(editor.log).containsExactly("add:b.txt", "save", "close").inOrder()
    }

    @Test
    fun removing_a_file_deletes_it_by_its_index_in_the_copy_and_reopens_without_it() = runBlocking<Unit> {
        val editor = FakeEditableDocument(mutableListOf(a, b))
        val (model, _) = model(
            library(),
            base = FakeEditableDocument(mutableListOf(a, b)),
            editor = editor,
            reopened = FakeEditableDocument(mutableListOf(b)),
        )
        assertThat(model.state.value.attachments.map { it.name }).containsExactly("a.txt", "b.txt").inOrder()

        val saved = model.editAttachments(emptyList(), setOf(0))

        assertThat(saved).isTrue()
        assertThat(editor.log).containsExactly("delete:0", "save", "close").inOrder()
        assertThat(model.state.value.attachments.map { it.name }).containsExactly("b.txt")
    }

    @Test
    fun a_removal_takes_the_file_at_its_index_even_when_another_file_has_the_same_name() = runBlocking<Unit> {
        // Two embedded files share a name. Removing the second must remove the second, not the first file with that name.
        val first = PdfAttachment(index = 0, name = "a.txt", mimeType = "text/plain", size = 1L)
        val second = PdfAttachment(index = 1, name = "a.txt", mimeType = "text/plain", size = 2L)
        val editor = FakeEditableDocument(mutableListOf(first, second))
        val (model, _) = model(
            library(),
            base = FakeEditableDocument(mutableListOf(first, second)),
            editor = editor,
            reopened = FakeEditableDocument(mutableListOf(first)),
        )

        val saved = model.editAttachments(emptyList(), setOf(1))

        assertThat(saved).isTrue()
        assertThat(editor.log).containsExactly("delete:1", "save", "close").inOrder()
        assertThat(editor.files.map { it.size }).containsExactly(1L)
        assertThat(model.state.value.attachments.map { it.size }).containsExactly(1L)
    }

    @Test
    fun several_removals_go_highest_index_first_so_each_index_is_the_file_the_list_showed() = runBlocking {
        val c = PdfAttachment(index = 2, name = "c.txt", mimeType = "text/plain", size = 5L)
        val editor = FakeEditableDocument(mutableListOf(a, b, c))
        val (model, _) = model(
            library(),
            base = FakeEditableDocument(mutableListOf(a, b, c)),
            editor = editor,
            reopened = FakeEditableDocument(mutableListOf(b)),
        )

        model.editAttachments(emptyList(), setOf(0, 2))

        assertThat(editor.log).containsExactly("delete:2", "delete:0", "save", "close").inOrder()
    }

    @Test
    fun the_copy_is_opened_on_the_first_tool_use_and_closed_once_when_the_sheet_closes() = runBlocking {
        val base = FakeEditableDocument(mutableListOf(a))
        val (model, engine) = model(
            library(),
            base = base,
            editor = FakeEditableDocument(mutableListOf(a)),
            reopened = FakeEditableDocument(mutableListOf(a)),
            openTool = false,
        )
        // Nothing is opened until a tool sheet asks for the file.
        assertThat(engine.opened).isEmpty()

        model.toolOpened()
        assertThat(engine.opened).hasSize(1)

        model.toolClosed()
        model.toolClosed()
        assertThat(base.log.count { it == "close" }).isEqualTo(1)
    }

    @Test
    fun the_banner_facts_are_read_from_a_copy_that_is_closed_again_at_once() = runBlocking<Unit> {
        val base = FakeEditableDocument(mutableListOf(a))
        val (model, engine) = model(
            library(),
            base = base,
            editor = FakeEditableDocument(mutableListOf(a)),
            reopened = FakeEditableDocument(mutableListOf(a)),
            openTool = false,
        )

        model.loadBannerFacts()

        assertThat(engine.opened).hasSize(1)
        assertThat(base.log).containsExactly("close")
        assertThat(model.state.value.attachments.map { it.name }).containsExactly("a.txt")
    }

    @Test
    fun a_failed_save_discards_the_copy_and_leaves_the_original_and_its_list_as_they_were() = runBlocking {
        val library = library()
        val (model, engine) = model(
            library,
            base = FakeEditableDocument(mutableListOf(a)),
            editor = FakeEditableDocument(mutableListOf(a), saveResult = false),
            reopened = FakeEditableDocument(mutableListOf(a, b)),
        )

        val saved = model.editAttachments(listOf(newFile("b.txt")), emptySet())

        assertThat(saved).isFalse()
        assertThat(library.replacements).isEmpty()
        assertThat(library.discarded).containsExactly(copy)
        assertThat(model.state.value.editFailed).isTrue()
        assertThat(model.state.value.editing).isFalse()
        assertThat(model.state.value.attachments.map { it.name }).containsExactly("a.txt")
        assertThat(engine.opened).hasSize(2)
    }

    @Test
    fun a_file_that_cannot_be_added_stops_the_edit_before_the_save() = runBlocking {
        val library = library()
        val editor = FakeEditableDocument(mutableListOf(a), addResult = false)
        val (model, _) = model(
            library,
            base = FakeEditableDocument(mutableListOf(a)),
            editor = editor,
            reopened = FakeEditableDocument(mutableListOf(a)),
        )

        val saved = model.editAttachments(listOf(newFile("b.txt")), emptySet())

        assertThat(saved).isFalse()
        assertThat(editor.log).containsExactly("add:b.txt", "close").inOrder()
        assertThat(library.replacements).isEmpty()
        assertThat(library.discarded).containsExactly(copy)
        assertThat(model.state.value.editFailed).isTrue()
    }

    @Test
    fun a_refused_snapshot_stops_the_edit_before_anything_is_copied() = runBlocking {
        val library = library().apply { snapshotOk = false }
        val (model, engine) = model(
            library,
            base = FakeEditableDocument(mutableListOf(a)),
            editor = FakeEditableDocument(mutableListOf(a)),
            reopened = FakeEditableDocument(mutableListOf(a)),
        )

        val saved = model.editAttachments(listOf(newFile("b.txt")), emptySet())

        assertThat(saved).isFalse()
        assertThat(engine.opened).hasSize(1)
        assertThat(library.replacements).isEmpty()
        assertThat(library.discarded).isEmpty()
        assertThat(model.state.value.editFailed).isTrue()
    }

    @Test
    fun a_copy_that_cannot_be_made_stops_the_edit() = runBlocking {
        val library = library().apply { copyOnEdit = null }
        val (model, engine) = model(
            library,
            base = FakeEditableDocument(mutableListOf(a)),
            editor = FakeEditableDocument(mutableListOf(a)),
            reopened = FakeEditableDocument(mutableListOf(a)),
        )

        val saved = model.editAttachments(listOf(newFile("b.txt")), emptySet())

        assertThat(saved).isFalse()
        assertThat(engine.opened).hasSize(1)
        assertThat(model.state.value.editFailed).isTrue()
    }

    @Test
    fun a_replacement_the_library_refuses_discards_the_copy_and_keeps_the_original() = runBlocking {
        val library = library().apply { replaceOk = false }
        val (model, _) = model(
            library,
            base = FakeEditableDocument(mutableListOf(a)),
            editor = FakeEditableDocument(mutableListOf(a)),
            reopened = FakeEditableDocument(mutableListOf(a, b)),
        )

        val saved = model.editAttachments(listOf(newFile("b.txt")), emptySet())

        assertThat(saved).isFalse()
        assertThat(library.discarded).containsExactly(copy)
        assertThat(model.state.value.attachments.map { it.name }).containsExactly("a.txt")
        assertThat(model.state.value.editFailed).isTrue()
    }

    @Test
    fun an_edit_with_nothing_in_it_changes_nothing_and_snapshots_nothing() = runBlocking {
        val library = library()
        val (model, engine) = model(
            library,
            base = FakeEditableDocument(mutableListOf(a)),
            editor = FakeEditableDocument(mutableListOf(a)),
            reopened = FakeEditableDocument(mutableListOf(a)),
        )

        val saved = model.editAttachments(emptyList(), emptySet())

        assertThat(saved).isTrue()
        assertThat(library.snapshots).isEmpty()
        assertThat(engine.opened).hasSize(1)
        assertThat(model.state.value.editFailed).isFalse()
    }

    @Test
    fun the_document_the_tools_hold_is_closed_when_it_is_reopened() = runBlocking {
        val base = FakeEditableDocument(mutableListOf(a))
        val (model, _) = model(
            library(),
            base = base,
            editor = FakeEditableDocument(mutableListOf(a)),
            reopened = FakeEditableDocument(mutableListOf(a, b)),
        )

        model.editAttachments(listOf(newFile("b.txt")), emptySet())

        assertThat(base.log).contains("close")
    }

    @Test
    fun a_library_that_throws_on_the_replacement_is_a_failed_edit_and_the_copy_is_discarded() = runBlocking<Unit> {
        val library = object : FakeViewerLibrary(file = original) {
            override suspend fun replacePdf(id: DocumentId, edited: File, pageCount: Int): Boolean =
                throw java.io.IOException("disk full")
        }.apply { copyOnEdit = copy }
        val (model, _) = model(
            library,
            base = FakeEditableDocument(mutableListOf(a)),
            editor = FakeEditableDocument(mutableListOf(a)),
            reopened = FakeEditableDocument(mutableListOf(a)),
        )

        val saved = model.editAttachments(listOf(newFile("b.txt")), emptySet())

        assertThat(saved).isFalse()
        assertThat(library.discarded).containsExactly(copy)
        assertThat(model.state.value.editing).isFalse()
        assertThat(model.state.value.editFailed).isTrue()
        assertThat(model.state.value.attachments.map { it.name }).containsExactly("a.txt")
    }

    @Test
    fun a_snapshot_that_throws_ends_the_edit_as_failed_instead_of_leaving_it_saving() = runBlocking {
        val library = object : FakeViewerLibrary(file = original) {
            override suspend fun snapshotPdf(id: DocumentId, reason: String): Boolean = throw IllegalStateException("store closed")
        }.apply { copyOnEdit = copy }
        val (model, engine) = model(
            library,
            base = FakeEditableDocument(mutableListOf(a)),
            editor = FakeEditableDocument(mutableListOf(a)),
            reopened = FakeEditableDocument(mutableListOf(a)),
        )

        val saved = model.editAttachments(listOf(newFile("b.txt")), emptySet())

        assertThat(saved).isFalse()
        assertThat(engine.opened).hasSize(1)
        assertThat(model.state.value.editing).isFalse()
        assertThat(model.state.value.editFailed).isTrue()
    }

    @Test
    fun a_file_that_is_gone_when_the_tools_reopen_is_reported_as_missing_not_read_for_ever() = runBlocking {
        val library = object : FakeViewerLibrary(file = original) {
            override suspend fun replacePdf(id: DocumentId, edited: File, pageCount: Int): Boolean {
                file = null
                return true
            }
        }.apply { copyOnEdit = copy }
        val (model, _) = model(
            library,
            base = FakeEditableDocument(mutableListOf(a)),
            editor = FakeEditableDocument(mutableListOf(a)),
            reopened = FakeEditableDocument(mutableListOf(a, b)),
        )

        val saved = model.editAttachments(listOf(newFile("b.txt")), emptySet())

        assertThat(saved).isTrue()
        assertThat(model.state.value.failure).isEqualTo(ViewerFailure.NOT_FOUND)
        assertThat(model.state.value.loading).isFalse()
    }
}
