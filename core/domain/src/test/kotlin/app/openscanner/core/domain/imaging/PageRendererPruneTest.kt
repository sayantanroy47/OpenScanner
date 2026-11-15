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

    /** A step that fails while [failing] is set, so a render loses it and is kept as a partial render. */
    private var failing = false
    private val flaky = object : PipelineStep {
        override val id: String = "flaky"

        override suspend fun process(input: StepInput): OsResult<StepOutput> =
            if (failing) OsResult.failure(app.openscanner.core.common.OsError.Failed("x")) else OsResult.success(StepOutput(input.pixels))
    }
    private val flakyRenderer by lazy { PageRenderer(temp.store, RenderPipeline(listOf(marking, flaky)), dispatchers) }

    @Test
    fun partial_and_preview_renders_do_not_pile_up() = runTest {
        val base = page()
        val magic = base.copy(recipe = base.recipe.copy(filter = FilterRef(FilterIds.MAGIC_COLOR)))
        val grey = base.copy(recipe = base.recipe.copy(filter = FilterRef(FilterIds.GRAYSCALE)))
        failing = true
        val firstPartial = flakyRenderer.render(magic).getOrNull()!!
        val secondPartial = flakyRenderer.render(grey).getOrNull()!!
        val preview = flakyRenderer.render(grey, preview = true).getOrNull()!!
        assertThat(File(firstPartial.path).exists()).isFalse()
        assertThat(File(secondPartial.path).isFile).isTrue()
        assertThat(File(preview.path).isFile).isTrue()

        failing = false
        val complete = flakyRenderer.render(magic).getOrNull()!!

        assertThat(File(complete.path).isFile).isTrue()
        assertThat(File(secondPartial.path).exists()).isFalse()
        assertThat(File(preview.path).exists()).isFalse()
    }

    @Test
    fun a_render_of_a_page_whose_document_was_purged_meanwhile_writes_nothing() = runTest {
        val base = page()
        // The document is purged while the render runs: the step deletes the original, as a purge deletes the document's folder.
        val purging = object : PipelineStep {
            override val id: String = "purge"

            override suspend fun process(input: StepInput): OsResult<StepOutput> {
                File(input.page.originalPath).parentFile?.listFiles()?.forEach { it.delete() }
                return OsResult.success(StepOutput(input.jpeg + byteArrayOf(1), 10, 20))
            }
        }
        val renderer = PageRenderer(temp.store, RenderPipeline(listOf(purging)), dispatchers)

        val result = renderer.render(base)

        assertThat(result.isSuccess).isFalse()
        assertThat(File(base.originalPath).parentFile?.listFiles().orEmpty().filter { it.name.startsWith("render_") }).isEmpty()
    }
}

