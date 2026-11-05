// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File

/** A page that could not be made leaves no folder behind, so a failed copy does not fill the disk it was meant to be written to. */
class PageFilesTest {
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
    fun `a duplicate whose picture cannot be copied leaves no folder for the new page`() = runTest {
        val document = repository.create(title = "Receipt")
        val missing = File(temp.store.documentDir(document.id), "pages/gone/original.jpg")
        val page = repository.addPage(document.id, missing.absolutePath, "hash", "engine")

        val result = repository.duplicatePage(page.id)

        assertThat(result.isSuccess).isFalse()
        assertThat(repository.pages(document.id)).hasSize(1)
        assertThat(File(temp.store.documentDir(document.id), "pages").listFiles()?.toList().orEmpty()).isEmpty()
    }
}
