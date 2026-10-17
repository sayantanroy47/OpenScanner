// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.PageOperations
import app.openscanner.core.domain.filter.FilterRegistry
import app.openscanner.core.domain.imaging.FilterSwatches
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.domain.imaging.PipelineStep
import app.openscanner.core.domain.imaging.RenderPipeline
import app.openscanner.core.domain.imaging.StepInput
import app.openscanner.core.domain.imaging.StepOutput
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.ops.BlurMode
import app.openscanner.core.domain.ops.BlurOp
import app.openscanner.core.domain.ops.BrushPaths
import app.openscanner.core.domain.ops.BrushStroke
import app.openscanner.core.domain.ops.InpaintOp
import app.openscanner.core.domain.quality.PageQualities
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.RecipeOpIds
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeImageOps
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionSource
import app.openscanner.engine.ocr.OcrDocumentCodec
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.ocr.QualityGrade
import app.openscanner.engine.ocr.RecognizerRegistry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The review screen's rules with the real view model, repository and page operations over fake tables
 * (FR-EDT-001, FR-EDT-002, FR-UX-005).
 *
 * Replaced: the pixels (a pipeline step that stamps its input) and the detector (which answers with a known quad).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewViewModelTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val captured = Quad(Point(0.1f, 0.1f), Point(0.9f, 0.1f), Point(0.9f, 0.9f), Point(0.1f, 0.9f))
    private val found = Quad(Point(0.2f, 0.15f), Point(0.8f, 0.15f), Point(0.8f, 0.85f), Point(0.2f, 0.85f))

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private var detection: Detection? = Detection(found, 0.9f, DetectionSource.ML)

    private val stamp = object : PipelineStep {
        override val id = "warp"

        override suspend fun process(input: StepInput): OsResult<StepOutput> =
            OsResult.success(StepOutput(input.jpeg + byteArrayOf(1), 10, 20))
    }

    @Before
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun resetMain() = Dispatchers.resetMain()

    private suspend fun document(pageCount: Int): Pair<DocumentId, List<PageId>> {
        val document = repository.create(title = "Doc", isDraft = false)
        val ids = (0 until pageCount).map { index ->
            val pageId = Ids.page()
            val original = temp.store.originalFile(document.id, pageId).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(index.toByte(), 7))
            }
            repository.addPage(
                documentId = document.id,
                originalPath = original.absolutePath,
                originalHash = "h$index",
                engineVersion = "capture",
                recipe = Recipe(quad = captured, capturedQuad = captured),
                pageId = pageId,
                width = 1000,
                height = 1400,
            )
            pageId
        }
        return document.id to ids
    }

    private val renderer by lazy { PageRenderer(temp.store, RenderPipeline(listOf(stamp)), dispatchers) }

    private fun viewModel(id: DocumentId, start: PageId?): ReviewViewModel = ReviewViewModel(
        documentId = id,
        startPageId = start,
        repository = repository,
        renderer = renderer,
        operations = PageOperations(repository),
        stillDetector = { _, _ -> detection },
        swatchMaker = FilterSwatches(renderer, FakeImageOps(), temp.store, dispatchers),
        filterSpecs = FilterRegistry.defaults().all,
        qualities = PageQualities(
            OcrJob(RecognizerRegistry(emptyList()), temp.store, { OsResult.success(Unit) }, dispatchers),
        ),
    )

    @Test
    fun it_opens_on_the_result_with_the_crop_from_the_camera() = runTest {
        val (id, pages) = document(2)
        val vm = viewModel(id, pages[1])
        val state = vm.uiState.value

        assertThat(state.mode).isEqualTo(ReviewMode.RESULT)
        assertThat(state.currentIndex).isEqualTo(1)
        assertThat(state.quad).isEqualTo(captured)
        assertThat(state.resultPath).isNotNull()
        // The crop editor's picture is the original, never the render.
        assertThat(state.originalPath).isEqualTo(repository.page(pages[1])!!.originalPath)
        assertThat(state.resultPath).isNotEqualTo(state.originalPath)
    }

    @Test
    fun entering_the_crop_runs_the_detector_on_the_original_and_auto_takes_its_answer() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.EnterCrop)
        assertThat(vm.uiState.value.mode).isEqualTo(ReviewMode.CROP)
        assertThat(vm.uiState.value.detectedQuad).isEqualTo(found)

        vm.onAction(ReviewAction.AutoCrop)
        assertThat(vm.uiState.value.quad).isEqualTo(found)
    }

    @Test
    fun auto_does_nothing_when_the_detector_found_no_page() = runTest {
        detection = null
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterCrop)

        vm.onAction(ReviewAction.AutoCrop)

        assertThat(vm.uiState.value.quad).isEqualTo(captured)
        assertThat(vm.uiState.value.detectedQuad).isNull()
    }

    @Test
    fun full_and_reset_move_to_the_whole_picture_and_to_the_camera_crop() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterCrop)

        vm.onAction(ReviewAction.FullCrop)
        assertThat(vm.uiState.value.quad).isEqualTo(Quad.FULL)
        vm.onAction(ReviewAction.ResetCrop)
        assertThat(vm.uiState.value.quad).isEqualTo(captured)
    }

    @Test
    fun done_keeps_the_crop_renders_again_and_offers_the_undo() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterCrop)
        vm.onAction(ReviewAction.SetQuad(found))

        vm.onAction(ReviewAction.CommitCrop)

        assertThat(vm.uiState.value.mode).isEqualTo(ReviewMode.RESULT)
        assertThat(repository.page(pages[0])!!.recipe.quad).isEqualTo(found)
        assertThat(vm.uiState.value.undo).isNotNull()

        vm.onAction(ReviewAction.Undo(vm.uiState.value.undo!!))
        assertThat(repository.page(pages[0])!!.recipe.quad).isEqualTo(captured)
    }

    @Test
    fun cancel_throws_away_what_was_dragged() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterCrop)
        vm.onAction(ReviewAction.SetQuad(found))

        vm.onAction(ReviewAction.CancelCrop)

        assertThat(vm.uiState.value.mode).isEqualTo(ReviewMode.RESULT)
        assertThat(vm.uiState.value.quad).isEqualTo(captured)
        assertThat(repository.page(pages[0])!!.recipe.quad).isEqualTo(captured)
    }

    @Test
    fun rotating_turns_the_recipe_and_can_be_undone() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.RotateClockwise)
        assertThat(repository.page(pages[0])!!.recipe.rotation).isEqualTo(90)
        assertThat(vm.uiState.value.currentPage!!.recipe.rotation).isEqualTo(90)

        vm.onAction(ReviewAction.Undo(vm.uiState.value.undo!!))
        assertThat(repository.page(pages[0])!!.recipe.rotation).isEqualTo(0)
        assertThat(vm.uiState.value.currentPage!!.recipe.rotation).isEqualTo(0)
    }

    @Test
    fun deleting_a_page_moves_on_and_undo_brings_it_back_in_place() = runTest {
        val (id, pages) = document(3)
        val vm = viewModel(id, pages[1])

        vm.onAction(ReviewAction.DeleteCurrent)
        assertThat(vm.uiState.value.pages.map { it.id }).containsExactly(pages[0], pages[2]).inOrder()

        vm.onAction(ReviewAction.Undo(vm.uiState.value.undo!!))
        assertThat(vm.uiState.value.pages.map { it.id }).containsExactly(pages[0], pages[1], pages[2]).inOrder()
    }

    @Test
    fun moving_a_page_reorders_the_document_and_can_be_undone() = runTest {
        val (id, pages) = document(3)
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.MoveCurrent(1))
        assertThat(repository.pages(id).map { it.id }).containsExactly(pages[1], pages[0], pages[2]).inOrder()

        vm.onAction(ReviewAction.Undo(vm.uiState.value.undo!!))
        assertThat(repository.pages(id).map { it.id }).containsExactly(pages[0], pages[1], pages[2]).inOrder()
    }

    @Test
    fun choosing_a_paper_size_writes_it_into_the_recipe() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])

        vm.onAction(
            ReviewAction.SetPaper(
                app.openscanner.core.model.PageSize(
                    preset = app.openscanner.core.model.PaperPreset.CUSTOM,
                    customWidthMm = 100f,
                    customHeightMm = 150f,
                ),
            ),
        )

        val saved = repository.page(pages[0])!!.recipe.pageSize
        assertThat(saved.preset).isEqualTo(app.openscanner.core.model.PaperPreset.CUSTOM)
        assertThat(saved.widthMm).isEqualTo(100f)
        assertThat(vm.uiState.value.paperSheetOpen).isFalse()
    }

    @Test
    fun an_empty_document_opens_without_crashing() = runTest {
        val document = repository.create(title = "Empty", isDraft = false)
        val vm = viewModel(document.id, null)
        assertThat(vm.uiState.value.hasPages).isFalse()
        assertThat(vm.uiState.value.loading).isFalse()
    }

    @Test
    fun strokes_are_collected_in_the_eraser_and_join_the_pages_operation_when_kept() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.EnterErase)
        assertThat(vm.uiState.value.mode).isEqualTo(ReviewMode.ERASE)
        vm.onAction(ReviewAction.AddStroke(BrushStroke(25, listOf(100 to 100, 200 to 200))))
        vm.onAction(ReviewAction.AddStroke(BrushStroke(25, listOf(300 to 300))))
        vm.onAction(ReviewAction.UndoStroke)
        assertThat(vm.uiState.value.eraserStrokes).hasSize(1)

        vm.onAction(ReviewAction.ApplyErase)
        assertThat(vm.uiState.value.mode).isEqualTo(ReviewMode.RESULT)
        assertThat(vm.uiState.value.eraserStrokes).isEmpty()
        val kept = repository.page(pages[0])!!.recipe.ops.single { it.op == RecipeOpIds.INPAINT }
        assertThat(BrushPaths.decode(kept.parameters.getValue(InpaintOp.PATHS))).hasSize(1)

        // A second visit adds to what was rubbed out before; it does not replace it.
        vm.onAction(ReviewAction.EnterErase)
        vm.onAction(ReviewAction.AddStroke(BrushStroke(10, listOf(500 to 500))))
        vm.onAction(ReviewAction.ApplyErase)
        val joined = repository.page(pages[0])!!.recipe.ops.single { it.op == RecipeOpIds.INPAINT }
        assertThat(BrushPaths.decode(joined.parameters.getValue(InpaintOp.PATHS))).hasSize(2)
    }

    @Test
    fun cancelling_the_eraser_keeps_nothing() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterErase)
        vm.onAction(ReviewAction.AddStroke(BrushStroke(25, listOf(100 to 100))))
        vm.onAction(ReviewAction.CancelErase)

        assertThat(vm.uiState.value.mode).isEqualTo(ReviewMode.RESULT)
        assertThat(repository.page(pages[0])!!.recipe.ops).isEmpty()
    }

    @Test
    fun a_clean_up_operation_is_put_on_with_its_parameters_and_taken_off_again() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.SetOpParameters(RecipeOpIds.COLOR_DROPOUT, mapOf("color" to "red")))
        assertThat(vm.uiState.value.ops[RecipeOpIds.COLOR_DROPOUT]).containsEntry("color", "red")

        vm.onAction(ReviewAction.SetOpParameters(RecipeOpIds.COLOR_DROPOUT, null))
        assertThat(vm.uiState.value.ops).doesNotContainKey(RecipeOpIds.COLOR_DROPOUT)
    }

    // ---- the blur brush (FR-EDT-018)

    /** A stroke of sixty points: a few dozen of them fill a recipe entry's text. */
    private fun longStroke(seed: Int) =
        BrushStroke(25, (0 until 60).map { (seed * 7 + it * 11) % 1000 to (it * 13 + seed) % 1000 })

    @Test
    fun blur_strokes_are_collected_and_joined_to_the_pages_blur_when_applied() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.EnterBlur)
        assertThat(vm.uiState.value.mode).isEqualTo(ReviewMode.BLUR)
        vm.onAction(ReviewAction.AddBlurStroke(BrushStroke(25, listOf(100 to 100, 200 to 200))))
        vm.onAction(ReviewAction.AddBlurStroke(BrushStroke(25, listOf(300 to 300))))
        vm.onAction(ReviewAction.UndoBlurStroke)
        assertThat(vm.uiState.value.blurStrokes).hasSize(1)

        vm.onAction(ReviewAction.ApplyBlur)

        assertThat(vm.uiState.value.mode).isEqualTo(ReviewMode.RESULT)
        assertThat(vm.uiState.value.blurStrokes).isEmpty()
        val kept = repository.page(pages[0])!!.recipe.ops.single { it.op == RecipeOpIds.BLUR }
        assertThat(BrushPaths.decode(kept.parameters.getValue(BlurOp.PATHS))).hasSize(1)
        assertThat(kept.parameters).containsEntry(BlurOp.MODE, BlurMode.PIXELATE.id)
        assertThat(kept.parameters).containsEntry(BlurOp.STRENGTH, "0.5")
    }

    @Test
    fun a_second_visit_adds_to_the_pages_blur_and_changes_its_mode_and_strength_for_all_of_it() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterBlur)
        vm.onAction(ReviewAction.AddBlurStroke(BrushStroke(25, listOf(100 to 100))))
        vm.onAction(ReviewAction.ApplyBlur)

        vm.onAction(ReviewAction.EnterBlur)
        // The page's own settings are where the second visit starts.
        assertThat(vm.uiState.value.blurMode).isEqualTo(BlurMode.PIXELATE)
        vm.onAction(ReviewAction.SetBlurMode(BlurMode.BLUR))
        vm.onAction(ReviewAction.SetBlurStrength(BLUR_STRONG))
        vm.onAction(ReviewAction.AddBlurStroke(BrushStroke(10, listOf(500 to 500))))
        vm.onAction(ReviewAction.ApplyBlur)

        val joined = repository.page(pages[0])!!.recipe.ops.single { it.op == RecipeOpIds.BLUR }
        assertThat(BrushPaths.decode(joined.parameters.getValue(BlurOp.PATHS))).hasSize(2)
        assertThat(joined.parameters).containsEntry(BlurOp.MODE, BlurMode.BLUR.id)
        assertThat(joined.parameters).containsEntry(BlurOp.STRENGTH, "1.0")
    }

    @Test
    fun entering_the_blur_reads_the_mode_and_strength_the_page_already_has() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterBlur)
        vm.onAction(ReviewAction.SetBlurMode(BlurMode.BLUR))
        vm.onAction(ReviewAction.SetBlurStrength(BLUR_LIGHT))
        vm.onAction(ReviewAction.AddBlurStroke(BrushStroke(25, listOf(100 to 100))))
        vm.onAction(ReviewAction.ApplyBlur)

        vm.onAction(ReviewAction.CancelBlur)
        vm.onAction(ReviewAction.EnterBlur)

        assertThat(vm.uiState.value.blurMode).isEqualTo(BlurMode.BLUR)
        assertThat(vm.uiState.value.blurStrength).isEqualTo(BLUR_LIGHT)
    }

    @Test
    fun cancelling_the_blur_keeps_nothing() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterBlur)
        vm.onAction(ReviewAction.AddBlurStroke(BrushStroke(25, listOf(100 to 100))))

        vm.onAction(ReviewAction.CancelBlur)

        assertThat(vm.uiState.value.mode).isEqualTo(ReviewMode.RESULT)
        assertThat(vm.uiState.value.blurStrokes).isEmpty()
        assertThat(repository.page(pages[0])!!.recipe.ops).isEmpty()
    }

    @Test
    fun applying_the_blur_with_no_strokes_only_leaves_the_brush_and_offers_no_undo() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterBlur)

        vm.onAction(ReviewAction.ApplyBlur)

        assertThat(vm.uiState.value.mode).isEqualTo(ReviewMode.RESULT)
        assertThat(vm.uiState.value.undo).isNull()
        assertThat(repository.page(pages[0])!!.recipe.ops).isEmpty()
    }

    @Test
    fun undoing_the_blur_takes_the_page_back_to_how_it_was() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterBlur)
        vm.onAction(ReviewAction.AddBlurStroke(BrushStroke(25, listOf(100 to 100))))
        vm.onAction(ReviewAction.ApplyBlur)
        assertThat(repository.page(pages[0])!!.recipe.ops).hasSize(1)

        vm.onAction(ReviewAction.Undo(vm.uiState.value.undo!!))

        assertThat(repository.page(pages[0])!!.recipe.ops).isEmpty()
    }

    @Test
    fun the_blur_and_the_eraser_keep_their_own_strokes_on_the_same_page() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterErase)
        vm.onAction(ReviewAction.AddStroke(BrushStroke(25, listOf(100 to 100))))
        vm.onAction(ReviewAction.ApplyErase)
        vm.onAction(ReviewAction.EnterBlur)
        vm.onAction(ReviewAction.AddBlurStroke(BrushStroke(25, listOf(500 to 500))))

        vm.onAction(ReviewAction.ApplyBlur)

        val ops = repository.page(pages[0])!!.recipe.ops
        assertThat(ops.map { it.op }).containsExactly(RecipeOpIds.INPAINT, RecipeOpIds.BLUR).inOrder()
        assertThat(BrushPaths.decode(ops[0].parameters.getValue(InpaintOp.PATHS))).hasSize(1)
        assertThat(BrushPaths.decode(ops[1].parameters.getValue(BlurOp.PATHS))).hasSize(1)
    }

    @Test
    fun the_blur_strength_is_kept_between_none_and_full() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterBlur)

        vm.onAction(ReviewAction.SetBlurStrength(5f))
        assertThat(vm.uiState.value.blurStrength).isEqualTo(1f)

        vm.onAction(ReviewAction.SetBlurStrength(-1f))
        assertThat(vm.uiState.value.blurStrength).isEqualTo(0f)
    }

    @Test
    fun clearing_the_blur_strokes_leaves_the_blur_on_screen_empty() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterBlur)
        vm.onAction(ReviewAction.AddBlurStroke(BrushStroke(25, listOf(100 to 100))))
        vm.onAction(ReviewAction.AddBlurStroke(BrushStroke(25, listOf(200 to 200))))

        vm.onAction(ReviewAction.ClearBlurStrokes)

        assertThat(vm.uiState.value.mode).isEqualTo(ReviewMode.BLUR)
        assertThat(vm.uiState.value.blurStrokes).isEmpty()
    }

    @Test
    fun a_blur_with_too_many_strokes_for_the_recipe_stays_on_screen_and_says_so() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterBlur)
        repeat(60) { vm.onAction(ReviewAction.AddBlurStroke(longStroke(it))) }

        vm.onAction(ReviewAction.ApplyBlur)

        assertThat(vm.uiState.value.messageKey).isEqualTo(ERROR_BRUSH_FULL)
        assertThat(vm.uiState.value.mode).isEqualTo(ReviewMode.BLUR)
        assertThat(vm.uiState.value.blurStrokes).hasSize(60)
        assertThat(repository.page(pages[0])!!.recipe.ops).isEmpty()

        repeat(20) { vm.onAction(ReviewAction.UndoBlurStroke) }
        vm.onAction(ReviewAction.ApplyBlur)

        assertThat(vm.uiState.value.mode).isEqualTo(ReviewMode.RESULT)
        val kept = repository.page(pages[0])!!.recipe.ops.single { it.op == RecipeOpIds.BLUR }
        assertThat(BrushPaths.decode(kept.parameters.getValue(BlurOp.PATHS))).hasSize(40)
    }

    @Test
    fun an_eraser_with_too_many_strokes_keeps_the_earlier_ones_and_the_new_ones_on_screen() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterErase)
        vm.onAction(ReviewAction.AddStroke(BrushStroke(25, listOf(100 to 100))))
        vm.onAction(ReviewAction.ApplyErase)
        vm.onAction(ReviewAction.EnterErase)
        repeat(60) { vm.onAction(ReviewAction.AddStroke(longStroke(it))) }

        vm.onAction(ReviewAction.ApplyErase)

        assertThat(vm.uiState.value.messageKey).isEqualTo(ERROR_BRUSH_FULL)
        assertThat(vm.uiState.value.mode).isEqualTo(ReviewMode.ERASE)
        assertThat(vm.uiState.value.eraserStrokes).hasSize(60)
        // The earlier stroke is still on the page: an overflow must not write over it with nothing.
        val kept = repository.page(pages[0])!!.recipe.ops.single { it.op == RecipeOpIds.INPAINT }
        assertThat(BrushPaths.decode(kept.parameters.getValue(InpaintOp.PATHS))).hasSize(1)
    }

    // ---- the grade of the text (M1 1.21-01)

    private fun writeText(pageId: PageId, documentId: DocumentId, confidence: Float, sharpness: Float?) {
        val word = OcrWord(
            "invoice",
            listOf(Point(0.1f, 0.1f), Point(0.2f, 0.1f), Point(0.2f, 0.12f), Point(0.1f, 0.12f)),
            confidence,
        )
        val result = OcrPageResult(
            pageId.value, listOf(OcrLine(listOf(word))), "en", "test", "1", sharpness = sharpness,
        )
        val file = temp.store.ocrFile(documentId, pageId)
        file.parentFile?.mkdirs()
        file.writeText(OcrDocumentCodec.encode(result))
    }

    @Test
    fun a_badly_read_page_suggests_a_retake_until_the_person_dismisses_it_for_that_page() = runTest {
        val (id, pages) = document(1)
        writeText(pages[0], id, confidence = 0.5f, sharpness = 0.3f)

        val vm = viewModel(id, pages[0])

        assertThat(vm.uiState.value.quality!!.grade).isIn(listOf(QualityGrade.C, QualityGrade.D))
        assertThat(vm.uiState.value.retakeSuggested).isTrue()

        vm.onAction(ReviewAction.DismissRetake)

        assertThat(vm.uiState.value.retakeSuggested).isFalse()
        assertThat(repository.page(pages[0])!!.qualityDismissed).isTrue()
    }

    @Test
    fun a_well_read_page_and_a_page_not_yet_read_suggest_nothing() = runTest {
        val (id, pages) = document(2)
        writeText(pages[0], id, confidence = 0.995f, sharpness = 0.95f)

        val read = viewModel(id, pages[0])
        val unread = viewModel(id, pages[1])

        assertThat(read.uiState.value.quality!!.grade).isEqualTo(QualityGrade.A)
        assertThat(read.uiState.value.retakeSuggested).isFalse()
        assertThat(unread.uiState.value.quality).isNull()
        assertThat(unread.uiState.value.retakeSuggested).isFalse()
    }
}
