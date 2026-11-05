// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pipeline

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.PageOperations
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.domain.imaging.PipelineStep
import app.openscanner.core.domain.imaging.RenderPipeline
import app.openscanner.core.domain.imaging.StepInput
import app.openscanner.core.domain.imaging.StepOutput
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.ProcessingState
import app.openscanner.core.model.Quad
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.RotationSource
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.imaging.PageAnalysis
import app.openscanner.engine.imaging.PageOrientation
import app.openscanner.engine.imaging.PageOrientationClassifier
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

    private val textRead = mutableListOf<PageId>()
    private var textFailsFor = emptySet<PageId>()
    private var textStage: PageTextStage? = null

    private fun pipeline(pagesAtOnce: Int = 1): DocumentPipeline {
        val renderer = PageRenderer(temp.store, RenderPipeline(listOf(stamp)), dispatchers)
        return DocumentPipeline(
            repository = repository,
            renderer = renderer,
            text = textStage,
            pagesAtOnce = pagesAtOnce,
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
    fun a_page_an_earlier_build_drew_is_drawn_again_without_its_text_being_read_again() = runTest {
        val (id, pages) = documentWithPages(2)
        textStage = PageTextStage { page ->
            textRead += page.id
            OsResult.success(Unit)
        }
        pipeline().process(id)
        textRead.clear()
        thumbnailsMade.clear()
        // An earlier build's drawing: the first page records another engine version than this build's render key.
        val stale = repository.pages(id).first()
        repository.setRender(stale.id, stale.renderPath!!, 100, 200, "warp-0+an-earlier-build")

        val drawn = pipeline().refreshRenders()

        assertThat(drawn).isEqualTo(1)
        assertThat(thumbnailsMade).containsExactly(pages[0])
        assertThat(textRead).isEmpty()
        // Nothing is stale any more, so a second sweep draws nothing.
        assertThat(pipeline().refreshRenders()).isEqualTo(0)
    }

    @Test
    fun a_document_being_processed_is_left_to_its_own_run_by_the_refresh() = runTest {
        val (id, _) = documentWithPages(1)
        repository.setProcessingState(id, ProcessingState.PROCESSING)

        assertThat(pipeline().refreshRenders()).isEqualTo(0)
        assertThat(thumbnailsMade).isEmpty()
    }

    @Test
    fun a_stage_that_throws_leaves_the_document_failed_and_never_processing() = runTest {
        val (id, _) = documentWithPages(2)
        textStage = PageTextStage { throw IllegalStateException("the text engine broke") }

        val result = pipeline().process(id)

        assertThat(result.isSuccess).isFalse()
        assertThat(repository.document(id)!!.processingState).isEqualTo(ProcessingState.FAILED)
    }

    @Test
    fun a_page_that_throws_does_not_stop_the_pages_after_it() = runTest {
        val (id, pages) = documentWithPages(3)
        textStage = PageTextStage { page ->
            textRead += page.id
            if (page.id == pages[0]) throw IllegalStateException("the text engine broke on one page")
            OsResult.success(Unit)
        }

        val result = pipeline().process(id)

        assertThat(result.isSuccess).isFalse()
        assertThat(textRead).containsExactlyElementsIn(pages).inOrder()
        repository.pages(id).forEach { assertThat(it.renderPath).isNotNull() }
        assertThat(repository.document(id)!!.processingState).isEqualTo(ProcessingState.FAILED)
    }

    @Test
    fun pages_worked_two_at_a_time_all_get_their_render_thumbnail_and_text() = runTest {
        val (id, pages) = documentWithPages(5)
        textStage = PageTextStage { page ->
            assertThat(page.thumbPath).isNotNull()
            synchronized(textRead) { textRead += page.id }
            OsResult.success(Unit)
        }

        val worked = pipeline(pagesAtOnce = 2).process(id).getOrNull()

        assertThat(worked).isEqualTo(5)
        assertThat(textRead).containsExactlyElementsIn(pages)
        assertThat(repository.document(id)!!.processingState).isEqualTo(ProcessingState.DONE)
    }

    @Test
    fun the_text_of_each_page_is_read_after_its_render_exists() = runTest {
        val (id, pages) = documentWithPages(3)
        textStage = PageTextStage { page ->
            // The render and the thumbnail are on the page by the time its text is read.
            assertThat(page.renderPath).isNotNull()
            assertThat(page.thumbPath).isNotNull()
            textRead += page.id
            OsResult.success(Unit)
        }

        pipeline().process(id)

        assertThat(textRead).containsExactlyElementsIn(pages).inOrder()
        assertThat(repository.document(id)!!.processingState).isEqualTo(ProcessingState.DONE)
    }

    @Test
    fun a_page_whose_text_fails_leaves_the_document_failed_but_every_page_is_still_tried() = runTest {
        val (id, pages) = documentWithPages(3)
        textFailsFor = setOf(pages[1])
        textStage = PageTextStage { page ->
            textRead += page.id
            if (page.id in
                textFailsFor
            )
                OsResult.failure(app.openscanner.core.common.OsError.Failed("ocr_failed"))
            else
                OsResult.success(Unit)
        }

        val outcome = pipeline().process(id)

        assertThat(outcome.errorOrNull()?.messageKey).isEqualTo("ocr_failed")
        assertThat(textRead).containsExactlyElementsIn(pages)
        assertThat(repository.document(id)!!.processingState).isEqualTo(ProcessingState.FAILED)
        // The renders and thumbnails the failure did not touch are all there for a retry to keep.
        repository.pages(id).forEach { assertThat(it.renderPath).isNotNull() }
    }

    @Test
    fun a_build_with_no_text_stage_renders_exactly_as_before() = runTest {
        val (id, _) = documentWithPages(2)
        textStage = null

        assertThat(pipeline().process(id).getOrNull()).isEqualTo(2)
        assertThat(textRead).isEmpty()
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

    // ---------------------------------------------------------------- orientation

    private class FakeClassifier(var answer: PageOrientation?) : PageOrientationClassifier {
        var asked = 0
        override suspend fun classify(page: LumaImage): PageOrientation? {
            asked++
            return answer
        }
    }

    private fun orientedPipeline(classifier: FakeClassifier): DocumentPipeline {
        val renderer = PageRenderer(temp.store, RenderPipeline(listOf(stamp)), dispatchers)
        val stage = OrientationStage(
            analyse = { PageAnalysis(8, 8, ByteArray(64), ByteArray(64), ByteArray(64)) },
            classifier = classifier,
        )
        return DocumentPipeline(
            repository,
            renderer,
            { page, _ ->
                temp.store.thumbFile(page.documentId, page.id).path.also { repository.setThumbnail(page.id, it) }
            },
            stage,
        )
    }

    @Test
    fun a_page_the_model_says_is_sideways_is_turned_upright_once() = runTest {
        val (id, pages) = documentWithPages(1)
        val classifier = FakeClassifier(PageOrientation(turnedClockwise = 90, confidence = 0.97f))

        orientedPipeline(classifier).process(id)

        val recipe = repository.page(pages[0])!!.recipe
        assertThat(recipe.rotation).isEqualTo(270)
        assertThat(recipe.orientationChecked).isTrue()
        assertThat(recipe.rotationSource).isEqualTo(RotationSource.AUTO)

        orientedPipeline(classifier).process(id)
        assertThat(classifier.asked).isEqualTo(1)
    }

    @Test
    fun a_page_the_user_turned_is_never_turned_back() = runTest {
        val (id, pages) = documentWithPages(1)
        repository.updateRecipe(
            pages[0],
            repository.page(pages[0])!!.recipe.copy(rotation = 90, rotationSource = RotationSource.USER),
        )
        val classifier = FakeClassifier(PageOrientation(turnedClockwise = 180, confidence = 0.99f))

        orientedPipeline(classifier).process(id)

        assertThat(repository.page(pages[0])!!.recipe.rotation).isEqualTo(90)
        assertThat(classifier.asked).isEqualTo(0)
    }

    @Test
    fun an_unsure_model_leaves_the_page_alone_but_does_not_ask_again() = runTest {
        val (id, pages) = documentWithPages(1)
        val classifier = FakeClassifier(PageOrientation(turnedClockwise = 90, confidence = 0.5f))

        orientedPipeline(classifier).process(id)

        val recipe = repository.page(pages[0])!!.recipe
        assertThat(recipe.rotation).isEqualTo(0)
        assertThat(recipe.orientationChecked).isTrue()
    }

    @Test
    fun a_photograph_is_never_turned_or_levelled() = runTest {
        val (id, pages) = documentWithPages(1)
        repository.setDocumentType(id, DocumentType.PHOTO, confidence = null)
        val classifier = FakeClassifier(PageOrientation(turnedClockwise = 90, confidence = 0.99f))

        orientedPipeline(classifier).process(id)

        val recipe = repository.page(pages[0])!!.recipe
        assertThat(recipe.rotation).isEqualTo(0)
        assertThat(recipe.straighten).isEqualTo(0f)
        assertThat(recipe.orientationChecked).isTrue()
        assertThat(classifier.asked).isEqualTo(0)
    }

    @Test
    fun an_upright_page_stays_as_it_is() = runTest {
        val (id, pages) = documentWithPages(1)
        orientedPipeline(FakeClassifier(PageOrientation(turnedClockwise = 0, confidence = 0.99f))).process(id)
        assertThat(repository.page(pages[0])!!.recipe.rotation).isEqualTo(0)
    }

    /** A text stage that says every page it reads is upside down, and turns it the way the app's `onTurned` does (A3-003). */
    private fun turningText(turnsSeen: MutableList<Int>): PageTextStage {
        val operations = PageOperations(repository)
        return PageTextStage { page ->
            textRead += page.id
            turnsSeen += page.recipe.rotation
            operations.turnUprightForText(page.id, HALF_TURN)
            OsResult.success(Unit)
        }
    }

    @Test
    fun a_page_whose_text_reads_upside_down_is_turned_once_rendered_again_and_read_again() = runTest {
        val (id, pages) = documentWithPages(1)
        val turnsSeen = mutableListOf<Int>()
        textStage = turningText(turnsSeen)

        pipeline().process(id)

        val page = repository.page(pages[0])!!
        assertThat(page.recipe.rotation).isEqualTo(HALF_TURN)
        assertThat(page.recipe.rotationSource).isEqualTo(RotationSource.AUTO)
        assertThat(page.recipe.textTurnChecked).isTrue()
        assertThat(page.recipe.orientationChecked).isTrue()
        // Rendered and thumbnailed for the turn, and the text read from the upright render.
        assertThat(stamp.runs).isEqualTo(2)
        assertThat(thumbnailsMade).containsExactly(pages[0], pages[0])
        assertThat(turnsSeen).containsExactly(0, HALF_TURN).inOrder()
        assertThat(repository.document(id)!!.processingState).isEqualTo(ProcessingState.DONE)

        // Running the pipeline again, with the text still "upside down", never turns the page a second time.
        pipeline().process(id)
        assertThat(repository.page(pages[0])!!.recipe.rotation).isEqualTo(HALF_TURN)
        assertThat(stamp.runs).isEqualTo(2)
    }

    @Test
    fun the_text_never_turns_a_page_the_person_turned() = runTest {
        val (id, pages) = documentWithPages(1)
        repository.updateRecipe(
            pages[0],
            repository.page(pages[0])!!.recipe.copy(rotation = 90, rotationSource = RotationSource.USER),
        )
        val turnsSeen = mutableListOf<Int>()
        textStage = turningText(turnsSeen)

        pipeline().process(id)

        assertThat(repository.page(pages[0])!!.recipe.rotation).isEqualTo(90)
        assertThat(turnsSeen).containsExactly(90)
        assertThat(stamp.runs).isEqualTo(1)
    }

    @Test
    fun a_reset_page_is_not_turned_by_its_text() = runTest {
        val (id, pages) = documentWithPages(1)
        PageOperations(repository).resetEdits(pages[0])
        textStage = turningText(mutableListOf())

        pipeline().process(id)

        assertThat(repository.page(pages[0])!!.recipe.rotation).isEqualTo(0)
    }

    private companion object {
        const val HALF_TURN = 180
    }
}
