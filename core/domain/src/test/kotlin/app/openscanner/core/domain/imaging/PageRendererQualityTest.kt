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
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.PagePixels
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * A render is made at the quality it is asked for and cached under that quality (A4c-012, A2-D05): an export's smaller render
 * is its own entry, encoded once from the pixels, and never replaces the page's render.
 */
class PageRendererQualityTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }

    /** The qualities the render's pixels were encoded at, in order. */
    private val encodes = mutableListOf<Int>()

    /** A pixel step that always makes a new picture, whose "JPEG" names the quality it was encoded at. */
    private val drawing = object : PipelineStep {
        override val id: String = "draw"

        override suspend fun process(input: StepInput): OsResult<StepOutput> {
            val picture = object : PagePixels {
                override val widthPx: Int = 10
                override val heightPx: Int = 20

                override fun encode(quality: Int): ByteArray {
                    encodes += quality
                    return "q$quality".encodeToByteArray()
                }

                override fun close() = Unit
            }
            return OsResult.success(StepOutput(picture))
        }
    }
    private val renderer by lazy { PageRenderer(temp.store, RenderPipeline(listOf(drawing)), dispatchers) }

    private suspend fun page(): Page {
        val doc = repository.create(title = "Doc", isDraft = false)
        val pageId = Ids.page()
        val original = temp.store.originalFile(doc.id, pageId).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(9, 9))
        }
        repository.addPage(doc.id, original.absolutePath, "h", "capture", pageId = pageId, width = 10, height = 20)
        val page = repository.page(pageId)!!
        return page.copy(recipe = page.recipe.copy(filter = FilterRef(FilterIds.MAGIC_COLOR)))
    }

    @Test
    fun the_render_quality_is_part_of_the_key_and_the_shipped_quality_keeps_the_plain_key() = runTest {
        val page = page()
        val plain = renderer.renderKey(page, page.recipe)

        assertThat(renderer.renderKey(page, page.recipe, ImageOps.RENDER_QUALITY)).isEqualTo(plain)
        assertThat(renderer.renderKey(page, page.recipe, 75)).isEqualTo("$plain-q75")
        assertThat(renderer.renderKey(page, page.recipe, 75)).isNotEqualTo(renderer.renderKey(page, page.recipe, 85))
        // Out-of-range qualities are the nearest real one, not a key of their own.
        assertThat(renderer.renderKey(page, page.recipe, 140)).isEqualTo(renderer.renderKey(page, page.recipe, 100))
    }

    @Test
    fun a_render_is_encoded_once_at_the_quality_asked_for() = runTest {
        val page = page()

        val own = renderer.render(page).getOrNull()!!
        val smaller = renderer.render(page, quality = 70).getOrNull()!!

        assertThat(encodes).containsExactly(ImageOps.RENDER_QUALITY, 70).inOrder()
        assertThat(File(own.path).readText()).isEqualTo("q${ImageOps.RENDER_QUALITY}")
        assertThat(File(smaller.path).readText()).isEqualTo("q70")
        assertThat(smaller.key).isEqualTo(renderer.renderKey(page, page.recipe, 70))
    }

    @Test
    fun a_render_at_another_quality_leaves_the_pages_render_in_place_and_is_found_again() = runTest {
        val page = page()
        val own = renderer.render(page).getOrNull()!!

        val smaller = renderer.render(page, quality = 70).getOrNull()!!
        val again = renderer.render(page, quality = 70).getOrNull()!!

        assertThat(smaller.path).isNotEqualTo(own.path)
        assertThat(File(own.path).isFile).isTrue()
        assertThat(again.cached).isTrue()
        assertThat(again.path).isEqualTo(smaller.path)
        assertThat(renderer.hasRender(page, page.recipe)).isTrue()
        assertThat(renderer.hasRender(page, page.recipe, 70)).isTrue()
        assertThat(encodes).hasSize(2)
    }
}
