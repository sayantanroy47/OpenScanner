// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Ids
import app.openscanner.core.model.Page
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File

/** A render of a variant of a page's recipe (a swatch base, the orientation check) must not delete the page's own render. */
class PageRendererPruneTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }

    /** A step that always changes the picture, so every render is written to its own file. */
    private val marking = object : PipelineStep {
        override val id: String = "mark"

        override suspend fun process(input: StepInput): OsResult<StepOutput> =
            OsResult.success(StepOutput(input.jpeg + input.recipe.contentHash().encodeToByteArray(), 10, 20))
    }
    private val renderer by lazy { PageRenderer(temp.store, RenderPipeline(listOf(marking)), dispatchers) }

    private suspend fun page(): Page {
        val doc = repository.create(title = "Doc", isDraft = false)
        val pageId = Ids.page()
        val original = temp.store.originalFile(doc.id, pageId).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(9, 9))
        }
        repository.addPage(doc.id, original.absolutePath, "h", "capture", pageId = pageId, width = 10, height = 20)
        return repository.page(pageId)!!
    }

    @Test
    fun a_variant_render_leaves_the_pages_render_in_place() = runTest {
        val base = page()
        val page = base.copy(recipe = base.recipe.copy(filter = FilterRef(FilterIds.MAGIC_COLOR)))
        val own = renderer.render(page).getOrNull()!!
        val bare = page.copy(recipe = page.recipe.copy(filter = FilterRef(FilterIds.ORIGINAL)))

        val variant = renderer.render(bare, current = false).getOrNull()!!

        assertThat(variant.path).isNotEqualTo(own.path)
        assertThat(File(own.path).isFile).isTrue()
        assertThat(File(variant.path).isFile).isTrue()
    }

    @Test
    fun a_new_current_render_still_replaces_the_one_before() = runTest {
        val base = page()
        val first = renderer.render(base.copy(recipe = base.recipe.copy(filter = FilterRef(FilterIds.MAGIC_COLOR))))
            .getOrNull()!!

        val second = renderer.render(base.copy(recipe = base.recipe.copy(filter = FilterRef(FilterIds.GRAYSCALE))))
            .getOrNull()!!

        assertThat(File(second.path).isFile).isTrue()
        assertThat(File(first.path).exists()).isFalse()
    }
}
