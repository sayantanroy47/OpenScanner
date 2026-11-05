// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.model.PageId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * The startup repair of a page move that died between its row and its folder (A14-005), and the capture time a page row keeps (A8-010).
 */
class PageFolderRepairTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()

    // Built on first use, not with the class: the rule's store is only valid from `before`, and a field initialiser runs earlier.
    private val repository by lazy {
        DocumentRepository(
            store.documents,
            store.pages,
            store.versions,
            temp.store,
            TestDispatchers(eager = true),
            now = { 100L },
        )
    }

    @Test
    fun `a page whose folder is still under the document it came from is moved into the row's document`() = runTest {
        val from = repository.create(title = "Old")
        val to = repository.create(title = "New")
        val pageId = PageId("moved-page")
        // The row was written first and names the new document; the folder was never renamed.
        val inNew = temp.store.originalFile(to.id, pageId)
        repository.addPage(to.id, inNew.absolutePath, "hash", "engine", pageId = pageId)
        val inOld = temp.store.originalFile(from.id, pageId)
        inOld.parentFile.mkdirs()
        inOld.writeText("picture")

        val repaired = repository.repairPageFolders()

        assertThat(repaired).isEqualTo(1)
        assertThat(inNew.readText()).isEqualTo("picture")
        assertThat(temp.store.pageDir(from.id, pageId).exists()).isFalse()
        assertThat(repository.page(pageId)!!.originalPath).isEqualTo(inNew.absolutePath)
    }

    @Test
    fun `a page whose files are in place is not touched`() = runTest {
        val document = repository.create(title = "Here")
        val pageId = PageId("kept-page")
        val original = temp.store.originalFile(document.id, pageId)
        original.parentFile.mkdirs()
        original.writeText("picture")
        repository.addPage(document.id, original.absolutePath, "hash", "engine", pageId = pageId)

        assertThat(repository.repairPageFolders()).isEqualTo(0)
        assertThat(original.readText()).isEqualTo("picture")
        assertThat(repository.page(pageId)!!.originalPath).isEqualTo(original.absolutePath)
    }

    @Test
    fun `a page keeps the capture time it was given, and one without a time is stamped now`() = runTest {
        val document = repository.create(title = "Photos")
        val taken = PageId("taken")
        val stamped = PageId("stamped")
        repository.addPage(document.id, "/none/a.jpg", "hash", "engine", pageId = taken, capturedAt = 555L)
        repository.addPage(document.id, "/none/b.jpg", "hash", "engine", pageId = stamped)

        val times = repository.capturedAtOf(document.id)

        assertThat(times).containsEntry(taken.value, 555L)
        assertThat(times).containsEntry(stamped.value, 100L)
    }
}
