// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Ids
import app.openscanner.core.model.Page
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.imaging.PagePixels
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File

/** A look change reuses the straightened page of the render before it, and gives the bytes a full render gives (S5-008). */
class PageRendererStraightenedTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }

    private val originalBytes = byteArrayOf(9, 9)
    private var warps = 0

    /** The straightening step: counted, so a test can see whether the page was warped again. */
    private val warp = object : PipelineStep {
        override val id: String = "warp"

        override suspend fun process(input: StepInput): OsResult<StepOutput> {
            warps++
            return OsResult.success(StepOutput(input.jpeg + "|warp".encodeToByteArray(), 10, 20))
        }
    }

    /** The look: runs after the straightening, and its bytes name the look. */
    private val look = object : PipelineStep {
        override val id: String = "filter"

        override suspend fun process(input: StepInput): OsResult<StepOutput> = OsResult.success(
            StepOutput(input.jpeg + "|look:${input.recipe.filter.id}".encodeToByteArray(), 10, 20),
        )
    }

    private val pipeline = RenderPipeline(listOf(warp, look))
    private val renderer by lazy { PageRenderer(temp.store, pipeline, dispatchers) }

    private suspend fun page(): Page {
        val doc = repository.create(title = "Doc", isDraft = false)
        val pageId = Ids.page()
        val original = temp.store.originalFile(doc.id, pageId).apply {
            parentFile?.mkdirs()
            writeBytes(originalBytes)
        }
        repository.addPage(doc.id, original.absolutePath, "h", "capture", pageId = pageId, width = 10, height = 20)
        return repository.page(pageId)!!
    }

    @Test
    fun a_look_change_straightens_once_and_gives_the_bytes_a_full_render_gives() = runTest {
        val base = page()
        val cache = StraightenedCache()
        val receipt = base.copy(recipe = base.recipe.copy(filter = FilterRef(FilterIds.RECEIPT)))
        val gray = base.copy(recipe = base.recipe.copy(filter = FilterRef(FilterIds.GRAYSCALE)))
        renderer.render(receipt, straightened = cache).getOrNull()!!
        val warpedBefore = warps

        val rendered = renderer.render(gray, straightened = cache).getOrNull()!!

        assertThat(warps).isEqualTo(warpedBefore)
        val expected = pipeline.run(StepInput(originalBytes, gray, gray.recipe)).jpeg
        assertThat(File(rendered.path).readBytes()).isEqualTo(expected)
    }

    @Test
    fun a_crop_change_straightens_again() = runTest {
        val base = page()
        val cache = StraightenedCache()
        renderer.render(base, straightened = cache).getOrNull()!!
        val warpedBefore = warps
        val cropped = base.copy(
            recipe = base.recipe.copy(
                quad = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f)),
            ),
        )

        renderer.render(cropped, straightened = cache).getOrNull()!!

        assertThat(warps).isEqualTo(warpedBefore + 1)
    }

    @Test
    fun the_cache_keeps_its_last_pages_and_closes_the_picture_it_pushes_out() {
        val cache = StraightenedCache(capacity = 2)
        val first = Picture()
        val second = Picture()
        val third = Picture()

        cache.put("a", StagedPixels(first, 1, 1, emptyMap(), emptyList()))
        cache.put("b", StagedPixels(second, 1, 1, emptyMap(), emptyList()))
        cache.put("c", StagedPixels(third, 1, 1, emptyMap(), emptyList()))

        assertThat(first.closed).isTrue()
        assertThat(second.closed).isFalse()
        assertThat(cache.get("a")).isNull()
        assertThat(cache.get("c")!!.pixels).isSameInstanceAs(third)
    }

    /** A picture that records whether it was given back. */
    private class Picture : PagePixels {
        var closed = false
        override val widthPx: Int = 1
        override val heightPx: Int = 1

        override fun encode(quality: Int): ByteArray = byteArrayOf(1)

        override fun close() {
            closed = true
        }
    }
}
