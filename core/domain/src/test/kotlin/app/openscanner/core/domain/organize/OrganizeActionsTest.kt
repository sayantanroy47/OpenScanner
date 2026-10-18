// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.organize

import app.openscanner.core.common.OsError
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderContents
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.database.DocumentTagEntity
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.export.ExporterRegistry
import app.openscanner.core.domain.export.PageSource
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.TagId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.doc
import app.openscanner.core.testing.folder
import app.openscanner.core.testing.seed
import app.openscanner.core.testing.tag
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * M2 2.1, FR-LIB-004: every bulk action, and that its undo puts back exactly what the action changed (each document in its own
 * folder, colour and pin; only the tags the action added; a folder and its contents; a tag and its links).
 */
class OrganizeActionsTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)

    // Built lazily: JUnit constructs this class before it runs the rule, so `temp.store` read in a field
    // initialiser hits the rule's uninitialised root. The first test body runs after the tree exists.
    private val documents by lazy { DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers) }
    private val folders = FolderRepository(store.folders, store.documents, dispatchers, now = { 100L })
    private val tags = TagRepository(store.tags, dispatchers, now = { 100L })
    private val exports by lazy {
        ExportDocument(
            ExporterRegistry(emptyList()),
            temp.store,
            PageSource { _, _, _ -> emptyList() },
            dispatchers,
        )
    }
    private val actions by lazy { OrganizeActions(documents, folders, tags, exports, dispatchers) }

    private fun ids(vararg values: String) = values.map { DocumentId(it) }

    private suspend fun folderOf(id: String): String? = store.documents.byId(id)?.folderId

    @Test
    fun moving_documents_then_undo_puts_each_back_in_the_folder_it_was_in() = runTest {
        store.seed(
            folders = listOf(folder("f1"), folder("f2")),
            documents = listOf(doc("a", folder = "f1"), doc("b", folder = "f2"), doc("c")),
        )

        val undo = actions.moveDocuments(ids("a", "b", "c"), FolderId("f2")).getOrNull()!!

        assertThat(folderOf("a")).isEqualTo("f2")
        assertThat(folderOf("c")).isEqualTo("f2")
        assertThat(undo.documentCount).isEqualTo(3)

        undo.undo()

        assertThat(folderOf("a")).isEqualTo("f1")
        assertThat(folderOf("b")).isEqualTo("f2")
        assertThat(folderOf("c")).isNull()
    }

    @Test
    fun moving_into_a_folder_that_does_not_exist_is_refused_and_nothing_moves() = runTest {
        store.seed(documents = listOf(doc("a")))

        val result = actions.moveDocuments(ids("a"), FolderId("missing"))

        assertThat(result.errorOrNull()).isEqualTo(OsError.NotFound)
        assertThat(folderOf("a")).isNull()
    }

    @Test
    fun an_empty_move_is_a_no_op_with_an_undo_that_does_nothing() = runTest {
        val undo = actions.moveDocuments(emptyList(), null).getOrNull()!!

        assertThat(undo.documentCount).isEqualTo(0)
        undo.undo()
    }

    @Test
    fun pinning_then_undo_restores_each_document_to_its_own_pin() = runTest {
        store.seed(documents = listOf(doc("a", pinned = true), doc("b")))

        val undo = actions.setPinned(ids("a", "b"), pinned = true).getOrNull()!!
        assertThat(store.documents.byId("a")?.pinned).isTrue()
        assertThat(store.documents.byId("b")?.pinned).isTrue()

        undo.undo()

        assertThat(store.documents.byId("a")?.pinned).isTrue()
        assertThat(store.documents.byId("b")?.pinned).isFalse()
    }

    @Test
    fun a_colour_label_then_undo_restores_each_document_to_its_own_colour() = runTest {
        store.seed(documents = listOf(doc("a", color = "SAGE"), doc("b")))

        val undo = actions.setColor(ids("a", "b"), DocumentColor.PLUM).getOrNull()!!
        assertThat(store.documents.byId("a")?.color).isEqualTo("PLUM")

        undo.undo()

        assertThat(store.documents.byId("a")?.color).isEqualTo("SAGE")
        assertThat(store.documents.byId("b")?.color).isNull()
    }

    @Test
    fun tagging_then_undo_removes_only_the_tags_the_action_added() = runTest {
        store.seed(
            documents = listOf(doc("a"), doc("b")),
            tags = listOf(tag("t1", "Tax"), tag("t2", "Home")),
        )
        store.tags.link(listOf(DocumentTagEntity("a", "t1")))

        val undo = actions.tagDocuments(ids("a", "b"), listOf(TagId("t1"), TagId("t2"))).getOrNull()!!
        undo.undo()

        assertThat(store.tags.linksOf(listOf("a", "b")).map { it.documentId to it.tagId })
            .containsExactly("a" to "t1")
    }

    @Test
    fun untagging_then_undo_puts_the_links_back() = runTest {
        store.seed(documents = listOf(doc("a"), doc("b")), tags = listOf(tag("t1", "Tax")))
        store.tags.link(listOf(DocumentTagEntity("a", "t1"), DocumentTagEntity("b", "t1")))

        val undo = actions.untagDocuments(ids("a", "b"), listOf(TagId("t1"))).getOrNull()!!
        assertThat(store.tags.linksOf(listOf("a", "b"))).isEmpty()

        undo.undo()

        assertThat(store.tags.linksOf(listOf("a", "b"))).hasSize(2)
    }

    @Test
    fun the_undo_of_two_tag_changes_combined_takes_them_back_in_reverse() = runTest {
        store.seed(documents = listOf(doc("a")), tags = listOf(tag("t1", "Tax"), tag("t2", "Home")))

        val added = actions.tagDocuments(ids("a"), listOf(TagId("t1"))).getOrNull()!!
        val removed = actions.untagDocuments(ids("a"), listOf(TagId("t1"))).getOrNull()!!
        val both = OrganizeUndo.combined(listOf(added, removed), documentCount = 1)

        both.undo()

        assertThat(store.tags.linksOf(listOf("a"))).isEmpty()
    }

    @Test
    fun deleting_a_folder_keeping_its_contents_then_undo_brings_it_back_whole() = runTest {
        store.seed(
            folders = listOf(folder("top"), folder("mid", parent = "top"), folder("kid", parent = "mid")),
            documents = listOf(doc("a", folder = "mid")),
        )

        val undo = actions.deleteFolder(FolderId("mid"), FolderContents.KEEP).getOrNull()!!
        assertThat(folderOf("a")).isEqualTo("top")

        undo.undo()

        assertThat(store.folders.byId("mid")?.parentId).isEqualTo("top")
        assertThat(store.folders.byId("kid")?.parentId).isEqualTo("mid")
        assertThat(folderOf("a")).isEqualTo("mid")
    }

    @Test
    fun deleting_a_folder_trashing_its_contents_then_undo_restores_the_documents() = runTest {
        store.seed(
            folders = listOf(folder("f")),
            documents = listOf(doc("a", folder = "f"), doc("b", folder = "f", trashedAt = 5L)),
        )

        val undo = actions.deleteFolder(FolderId("f"), FolderContents.TRASH).getOrNull()!!
        assertThat(store.documents.byId("a")?.trashedAt).isNotNull()
        assertThat(store.folders.byId("f")).isNull()

        undo.undo()

        assertThat(store.folders.byId("f")).isNotNull()
        assertThat(store.documents.byId("a")?.trashedAt).isNull()
        assertThat(folderOf("a")).isEqualTo("f")
        assertThat(store.documents.byId("b")?.trashedAt).isEqualTo(5L)
    }

    @Test
    fun deleting_a_tag_then_undo_brings_back_the_tag_and_its_links() = runTest {
        store.seed(documents = listOf(doc("a")), tags = listOf(tag("t1", "Tax")))
        store.tags.link(listOf(DocumentTagEntity("a", "t1")))

        val undo = actions.deleteTag(TagId("t1")).getOrNull()!!
        assertThat(store.tags.byId("t1")).isNull()

        undo.undo()

        assertThat(store.tags.byId("t1")?.name).isEqualTo("Tax")
        assertThat(store.tags.linksOf(listOf("a"))).hasSize(1)
    }

    @Test
    fun creating_a_folder_under_a_missing_parent_is_refused() = runTest {
        assertThat(actions.createFolder("New", FolderId("missing")).errorOrNull()).isEqualTo(OsError.NotFound)
    }

    @Test
    fun an_export_of_an_empty_selection_is_refused() = runTest {
        val result = actions.exportDocuments(emptyList(), ExportSpec(format = ExportFormat.PDF))

        assertThat(result.errorOrNull()).isEqualTo(OsError.NotFound)
    }
}
