// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pipeline

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.domain.imaging.PipelineStep
import app.openscanner.core.domain.imaging.RenderPipeline
import app.openscanner.core.domain.imaging.StepInput
import app.openscanner.core.domain.imaging.StepOutput
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.ProcessingState
import app.openscanner.core.model.Quad
import app.openscanner.core.model.Recipe
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File

class DocumentPipelineTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    /** A step that makes a recognisably different file from its input, so the renderer has something to write. */
    private val stamp = object : PipelineStep {
        override val id = "warp"
        var runs = 0

        override suspend fun process(input: StepInput): OsResult<StepOutput> {
            runs++
            return OsResult.success(StepOutput(input.jpeg + byteArrayOf(9), 100, 200))
        }
    }

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private val thumbnailsMade = mutableListOf<PageId>()

    private fun pipeline(): DocumentPipeline {
        val renderer = PageRenderer(temp.store, RenderPipeline(listOf(stamp)), dispatchers)
        return DocumentPipeline(
            repository = repository,
            renderer = renderer,
            thumbnails = ThumbnailWriter { page, _ ->
                thumbnailsMade += page.id
                val file = temp.store.thumbFile(page.documentId, page.id).apply {
                    parentFile?.mkdirs()
                    writeBytes(byteArrayOf(1))
                }
                repository.setThumbnail(page.id, file.absolutePath)
                file.absolutePath
            },
        )
    }

    private suspend fun documentWithPages(count: Int): Pair<DocumentId, List<PageId>> {
        val document = repository.create(title = "Doc", isDraft = false)
        val ids = (0 until count).map {
            val pageId = Ids.page()
            val original = temp.store.originalFile(document.id, pageId).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(1, 2, 3))
            }
            repository.addPage(
                documentId = document.id,
                originalPath = original.absolutePath,
                originalHash = "h$it",
                engineVersion = "capture",
                pageId = pageId,
                width = 10,
                height = 20,
            )
            pageId
        }
        return document.id to ids
    }

    @Test
    fun every_page_gets_a_render_and_a_thumbnail_and_the_document_is_done() = runTest {
        val (id, pages) = documentWithPages(3)
        val worked = pipeline().process(id).getOrNull()

        assertThat(worked).isEqualTo(3)
        assertThat(thumbnailsMade).containsExactlyElementsIn(pages)
        repository.pages(id).forEach { page ->
            assertThat(page.renderPath).isNotNull()
            assertThat(File(page.renderPath!!).isFile).isTrue()
            assertThat(page.thumbPath).isNotNull()
        }
        assertThat(repository.document(id)!!.processingState).isEqualTo(ProcessingState.DONE)
    }

    @Test
    fun running_it_again_does_no_work() = runTest {
        val (id, _) = documentWithPages(2)
        val first = pipeline()
        first.process(id)
        val runsAfterFirst = stamp.runs

        val worked = first.process(id).getOrNull()

        assertThat(worked).isEqualTo(0)
        assertThat(stamp.runs).isEqualTo(runsAfterFirst)
    }

    @Test
    fun only_the_page_whose_recipe_changed_is_rendered_again() = runTest {
        val (id, pages) = documentWithPages(3)
        val pipeline = pipeline()
        pipeline.process(id)
        thumbnailsMade.clear()

        repository.updateRecipe(pages[1], Recipe(quad = Quad.FULL.copy()).copy(rotation = 90))
        val worked = pipeline.process(id).getOrNull()

        assertThat(worked).isEqualTo(1)
        assertThat(thumbnailsMade).containsExactly(pages[1])
    }

    @Test
    fun a_missing_original_fails_that_page_and_the_rest_still_finish() = runTest {
        val (id, pages) = documentWithPages(3)
        File(repository.page(pages[0])!!.originalPath).delete()

        val result = pipeline().process(id)

        assertThat(result.isSuccess).isFalse()
        assertThat(repository.document(id)!!.processingState).isEqualTo(ProcessingState.FAILED)
        assertThat(repository.page(pages[1])!!.renderPath).isNotNull()
        assertThat(repository.page(pages[2])!!.renderPath).isNotNull()
    }

    @Test
    fun a_document_with_no_pages_is_left_alone() = runTest {
        val document = repository.create(title = "Empty", isDraft = false)
        assertThat(pipeline().process(document.id).getOrNull()).isEqualTo(0)
    }
}
