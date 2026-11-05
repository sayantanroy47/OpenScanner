// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.capture

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

/** A captured page is written as a file and then as its row, and a cancelled capture is not reported as a failed save (A1b-023). */
class CapturePersistenceTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val db = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(
            db.documents, db.pages, db.versions, temp.store, dispatchers,
            search = db.search, ocrResults = db.ocrResults,
        )
    }
    private val persistence by lazy { CapturePersistence(repository, temp.store, dispatchers) }

    @Test
    fun `a captured page is kept with its file`() = runTest {
        val draft = repository.create(title = "Stack", sourceMode = SourceMode.DOCUMENT, isDraft = true)

        val saved = persistence.persistPage(draft.id, openStream = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }, width = 10, height = 10)

        assertThat(saved.isSuccess).isTrue()
        val page = repository.pages(draft.id).single()
        assertThat(File(page.originalPath).readBytes()).isEqualTo(byteArrayOf(1, 2, 3))
    }

    @Test
    fun `a cancellation during the capture is passed on, not reported as a page that failed to save`() = runTest {
        val draft = repository.create(title = "Stack", sourceMode = SourceMode.DOCUMENT, isDraft = true)
        val cancelled = CancellationException("the camera was closed")

        val thrown = runCatching {
            persistence.persistPage(draft.id, openStream = { throw cancelled }, width = 10, height = 10)
        }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(CancellationException::class.java)
        assertThat(repository.pages(draft.id)).isEmpty()
    }

    @Test
    fun `the camera's focal length is written with the page's first recipe`() = runTest {
        // CROSS-2: one write per shot, so the camera no longer updates the recipe after the page is kept.
        val draft = repository.create(title = "Stack", sourceMode = SourceMode.DOCUMENT, isDraft = true)

        persistence.persistPage(
            draft.id,
            openStream = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
            width = 10,
            height = 10,
            focalOfLongEdge = 0.78f,
        )
        persistence.persistPage(draft.id, openStream = { ByteArrayInputStream(byteArrayOf(4)) }, width = 10, height = 10)

        val (measured, unmeasured) = repository.pages(draft.id)
        assertThat(measured.recipe.focalOfLongEdge).isEqualTo(0.78f)
        assertThat(unmeasured.recipe.focalOfLongEdge).isNull()
    }
}
