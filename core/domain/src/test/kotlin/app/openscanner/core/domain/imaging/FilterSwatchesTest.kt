// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.filter.FilterRegistry
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Ids
import app.openscanner.core.model.Page
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeImageOps
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File

/** The strip shows each filter on the page itself, once per crop (M1 1.6-06). */
class FilterSwatchesTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private val ops = FakeImageOps()
    private val renderer by lazy { PageRenderer(temp.store, RenderPipeline(emptyList()), dispatchers) }
    private val swatches by lazy { FilterSwatches(renderer, ops, temp.store, dispatchers) }
    private val specs = FilterRegistry.defaults().all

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
    fun every_filter_gets_a_file_made_by_running_that_filter() = runTest {
        val made = swatches.make(page(), specs)

        assertThat(made.keys).containsExactlyElementsIn(specs.map { it.id })
        assertThat(made.values.all { File(it).length() > 0 }).isTrue()
        specs.filter { it.id != FilterIds.ORIGINAL }.forEach { spec ->
            assertThat(ops.calls).contains("filter:${spec.id}")
        }
    }

    @Test
    fun a_second_request_for_the_same_crop_does_no_work() = runTest {
        val page = page()
        swatches.make(page, specs)
        val before = ops.calls.size
        val again = swatches.make(page, specs)

        assertThat(again).hasSize(specs.size)
        assertThat(ops.calls.size).isEqualTo(before)
    }

    @Test
    fun a_changed_crop_makes_new_swatches() = runTest {
        val page = page()
        val first = swatches.make(page, specs)
        val turned = page.copy(recipe = page.recipe.copy(rotation = 90))
        val second = swatches.make(turned, specs)

        assertThat(second.values).containsNoneIn(first.values)
    }

    @Test
    fun a_page_that_cannot_be_rendered_has_no_swatches_rather_than_wrong_ones() = runTest {
        val page = page()
        File(page.originalPath).delete()

        assertThat(swatches.make(page, specs)).isEmpty()
    }

    @Test
    fun the_swatches_of_one_crop_are_one_set_whatever_the_look() = runTest {
        val page = page()
        val receipt = page.copy(recipe = page.recipe.copy(filter = FilterRef(FilterIds.RECEIPT), adjust = Adjustments(brightness = 0.3f)))
        val turned = page.copy(recipe = page.recipe.copy(rotation = 90))

        assertThat(swatches.swatchKey(receipt)).isEqualTo(swatches.swatchKey(page))
        assertThat(swatches.swatchKey(turned)).isNotEqualTo(swatches.swatchKey(page))
    }

    @Test
    fun the_swatches_are_made_from_the_straightened_picture_the_screen_already_has() = runTest {
        var warps = 0
        val warp = object : PipelineStep {
            override val id = "warp"

            override suspend fun process(input: StepInput): OsResult<StepOutput> {
                warps++
                return OsResult.success(StepOutput(input.jpeg + byteArrayOf(1), 10, 20))
            }
        }
        val look = object : PipelineStep {
            override val id = "filter"

            override suspend fun process(input: StepInput): OsResult<StepOutput> =
                OsResult.success(StepOutput(input.jpeg, 10, 20))
        }
        val drawing = PageRenderer(temp.store, RenderPipeline(listOf(warp, look)), dispatchers)
        val page = page()
        val screen = StraightenedCache()
        drawing.render(page.copy(recipe = page.recipe.copy(filter = FilterRef(FilterIds.RECEIPT))), straightened = screen)
        val warpsBefore = warps

        val made = FilterSwatches(drawing, ops, temp.store, dispatchers).make(page, specs, straightened = screen)

        assertThat(made).hasSize(specs.size)
        assertThat(warps).isEqualTo(warpsBefore)
    }
}
