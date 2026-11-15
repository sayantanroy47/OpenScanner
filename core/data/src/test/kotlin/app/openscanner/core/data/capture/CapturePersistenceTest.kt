// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.capture

import app.openscanner.core.common.OsError
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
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

    // ---------------------------------------------------------------- pages kept before their outline (R01a-003)

    private val viewport = Quad(Point(0.125f, 0f), Point(0.875f, 0f), Point(0.875f, 1f), Point(0.125f, 1f))
    private val live = Quad(Point(0.2f, 0.1f), Point(0.8f, 0.1f), Point(0.8f, 0.9f), Point(0.2f, 0.9f))
    private val found = Quad(Point(0.21f, 0.12f), Point(0.79f, 0.11f), Point(0.8f, 0.88f), Point(0.2f, 0.9f))

    @Test
    fun `the note of an unsettled outline reads back as it was written and a torn one is not trusted`() {
        val note = UnsettledOutline(viewport, provisional = live, live = live, modeId = "receipt")
        assertThat(UnsettledOutline.decode(note.encode())).isEqualTo(note)
        val none = note.copy(provisional = viewport, live = null)
        assertThat(UnsettledOutline.decode(none.encode())).isEqualTo(none)

        assertThat(UnsettledOutline.decode(note.encode().lines().take(3).joinToString("\n"))).isNull()
        assertThat(UnsettledOutline.decode("something else\n1 2\n3\n-\nx\n")).isNull()
    }

    @Test
    fun `a page kept before its outline is settled says so until it is settled`() = runTest {
        val draft = repository.create(title = "Stack", sourceMode = SourceMode.DOCUMENT, isDraft = true)
        val note = UnsettledOutline(viewport, provisional = live, live = live, modeId = "document")

        val page = persistence.persistPage(
            draft.id,
            openStream = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
            width = 10,
            height = 10,
            quad = live,
            unsettled = note,
        ).getOrNull()!!

        // A process death here: the reopened draft knows the page is still to be settled, and how.
        assertThat(persistence.resumeSession(draft.id).getOrNull()!!.unsettled).containsExactly(page.id, note)
        assertThat(persistence.readOriginal(page.originalPath)).isEqualTo(byteArrayOf(1, 2, 3))

        assertThat(persistence.settleOutline(draft.id, page.id, provisional = live, quad = found).isSuccess).isTrue()

        val recipe = repository.page(page.id)!!.recipe
        assertThat(recipe.quad).isEqualTo(found)
        assertThat(recipe.capturedQuad).isEqualTo(found)
        assertThat(persistence.resumeSession(draft.id).getOrNull()!!.unsettled).isEmpty()
    }

    @Test
    fun `settling an outline keeps a crop the person already moved and the filter a mode chose`() = runTest {
        val draft = repository.create(title = "Stack", sourceMode = SourceMode.DOCUMENT, isDraft = true)
        val page = persistence.persistPage(
            draft.id,
            openStream = { ByteArrayInputStream(byteArrayOf(1)) },
            width = 10,
            height = 10,
            quad = live,
            unsettled = UnsettledOutline(viewport, provisional = live, live = live, modeId = "document"),
        ).getOrNull()!!
        val moved = Quad(Point(0.3f, 0.3f), Point(0.7f, 0.3f), Point(0.7f, 0.7f), Point(0.3f, 0.7f))
        repository.transformRecipe(page.id) { it.copy(quad = moved, filter = it.filter.copy(id = "receipt")) }

        persistence.settleOutline(draft.id, page.id, provisional = live, quad = found)

        val recipe = repository.page(page.id)!!.recipe
        assertThat(recipe.quad).isEqualTo(moved)
        assertThat(recipe.filter.id).isEqualTo("receipt")
        // The camera's own outline, which Reset goes back to, is the one it settled on.
        assertThat(recipe.capturedQuad).isEqualTo(found)
    }

    @Test
    fun `settling the outline of a page that has gone is not found and leaves nothing behind`() = runTest {
        val draft = repository.create(title = "Stack", sourceMode = SourceMode.DOCUMENT, isDraft = true)
        val page = persistence.persistPage(
            draft.id,
            openStream = { ByteArrayInputStream(byteArrayOf(1)) },
            width = 10,
            height = 10,
            quad = live,
            unsettled = UnsettledOutline(viewport, provisional = live, live = null, modeId = "document"),
        ).getOrNull()!!
        persistence.discardPage(page.id)

        val result = persistence.settleOutline(draft.id, page.id, provisional = live, quad = found)

        assertThat(result.errorOrNull()).isEqualTo(OsError.NotFound)
        assertThat(temp.store.pageDir(draft.id, page.id).exists()).isFalse()
    }
}
