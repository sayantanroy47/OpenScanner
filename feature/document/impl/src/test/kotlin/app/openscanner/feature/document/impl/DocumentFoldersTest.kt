// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExporterRegistry
import app.openscanner.core.domain.export.PageSource
import app.openscanner.core.domain.organize.OrganizeActions
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FolderId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.doc
import app.openscanner.core.testing.folder
import app.openscanner.core.testing.seed
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * "Move to folder" from a document's overflow (Milestone R, R.fix1): the move is the Library's own, so its undo puts the document back
 * in the folder it was in, and a folder that is not there moves nothing.
 */
class DocumentFoldersTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)

    // Built lazily: JUnit constructs this class before it runs the rule, so the rule's store is read only once the test body runs.
    private val documents by lazy { DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers) }
    private val folders by lazy { FolderRepository(store.folders, store.documents, dispatchers, now = { 100L }) }
    private val tags by lazy { TagRepository(store.tags, dispatchers, now = { 100L }) }
    private val exports by lazy {
        ExportDocument(ExporterRegistry(emptyList()), temp.store, PageSource { _, _, _ -> emptyList() }, dispatchers)
    }
    private val moves by lazy {
        DocumentFolders(OrganizeActions(documents, folders, tags, exports, dispatchers), folders)
    }

    private suspend fun folderOf(id: String): String? = store.documents.byId(id)?.folderId

    @Test
    fun `moving a document into a folder puts it there, and its undo puts it back where it was`() = runTest {
        store.seed(folders = listOf(folder("f1"), folder("f2")), documents = listOf(doc("a", folder = "f1")))

        val undo = moves.move(DocumentId("a"), FolderId("f2")).getOrNull()!!
        assertThat(folderOf("a")).isEqualTo("f2")

        undo.undo()
        assertThat(folderOf("a")).isEqualTo("f1")
    }

    @Test
    fun `moving to the top level takes the document out of its folder, and its undo gives the folder back`() = runTest {
        store.seed(folders = listOf(folder("f1")), documents = listOf(doc("a", folder = "f1")))

        val undo = moves.move(DocumentId("a"), null).getOrNull()!!
        assertThat(folderOf("a")).isNull()

        undo.undo()
        assertThat(folderOf("a")).isEqualTo("f1")
    }

    @Test
    fun `a folder that is not there moves nothing and says so`() = runTest {
        store.seed(documents = listOf(doc("a")))

        assertThat(moves.move(DocumentId("a"), FolderId("missing")).isSuccess).isFalse()
        assertThat(folderOf("a")).isNull()
    }

    @Test
    fun `a new folder is made at the top level, ready for the document to move into`() = runTest {
        val created = moves.createFolder("Receipts").getOrNull()!!

        assertThat(created.name).isEqualTo("Receipts")
        assertThat(created.parentId).isNull()
    }
}
