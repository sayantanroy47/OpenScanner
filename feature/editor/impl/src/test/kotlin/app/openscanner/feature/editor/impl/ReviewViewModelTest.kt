// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.lifecycle.SavedStateHandle
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.trash.PageTrash
import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.domain.document.PageOperations
import app.openscanner.core.domain.document.UndoToken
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
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.model.QualityFlag
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.RecipeOp
import app.openscanner.core.model.RecipeOpIds
import app.openscanner.core.model.RotationSource
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeImageOps
import app.openscanner.core.testing.FakeTrashItemDao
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File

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
    private val moved = Quad(Point(0.3f, 0.3f), Point(0.7f, 0.3f), Point(0.7f, 0.7f), Point(0.3f, 0.7f))

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private var detection: Detection? = Detection(found, 0.9f, DetectionSource.ML)

    /** The Trash's page kind, as the document feature contributes it: put back and delete forever through [PageTrash]. */
    private val pageHandler: TrashKindHandler by lazy {
        val pages = PageTrash(repository)
        object : TrashKindHandler {
            override val kind: String = TrashKinds.PAGE
            override val labelRes: Int = 0
            override suspend fun putBack(item: TrashItem): Boolean = pages.putBack(item)
            override suspend fun deleteForever(item: TrashItem) = pages.deleteForever(item)
        }
    }
    private val trash by lazy { TrashRepository(FakeTrashItemDao(), repository, setOf(pageHandler), dispatchers) }
    private val folders by lazy { FolderRepository(store.folders, store.documents, dispatchers) }

    /** The title a deleted page takes in Trash, as the screen passes it (`os_feature_editor_impl_trash_page_title`). */
    private val trashTitle = "%1\$s, page %2\$d"

    private val stamp = object : PipelineStep {
        override val id = "warp"

        override suspend fun process(input: StepInput): OsResult<StepOutput> =
            OsResult.success(StepOutput(input.jpeg + byteArrayOf(1), 10, 20))
    }

    @Before
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun resetMain() = Dispatchers.resetMain()

    private suspend fun document(pageCount: Int, sourceMode: SourceMode = SourceMode.DOCUMENT): Pair<DocumentId, List<PageId>> {
        val document = repository.create(title = "Doc", sourceMode = sourceMode, isDraft = false)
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

    private fun viewModel(
        id: DocumentId,
        start: PageId?,
        renderer: PageRenderer = this.renderer,
        handle: SavedStateHandle = SavedStateHandle(),
    ): ReviewViewModel = ReviewViewModel(
        documentId = id,
        startPageId = start,
        handle = handle,
        repository = repository,
        renderer = renderer,
        operations = PageOperations(repository),
        stillDetector = { _, _ -> detection },
        swatchMaker = FilterSwatches(renderer, FakeImageOps(), temp.store, dispatchers),
        qualities = PageQualities(
            OcrJob(RecognizerRegistry(emptyList()), temp.store, { OsResult.success(Unit) }, dispatchers),
        ),
        trash = trash,
        folders = folders,
        filters = FilterRegistry.defaults().all,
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
    fun a_page_retaken_by_the_camera_replaces_the_one_on_screen() = runTest {
        val (id, pages) = document(2)
        val vm = viewModel(id, pages[1])

        // What the camera's retake does (CapturePersistence.replacePage): the new page takes the old one's place, and the
        // old one goes.
        val retaken = Ids.page()
        val original = temp.store.originalFile(id, retaken).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(9, 9))
        }
        repository.addPage(
            documentId = id,
            originalPath = original.absolutePath,
            originalHash = "retaken",
            engineVersion = "capture",
            recipe = Recipe(quad = found, capturedQuad = found),
            pageId = retaken,
            width = 1000,
            height = 1400,
        )
        repository.reorderPages(id, listOf(pages[0], retaken, pages[1]))
        repository.deletePage(pages[1])
        // The Review waits for the page list to settle before it shows the change.
        advanceTimeBy(1_000)
        runCurrent()

        val state = vm.uiState.value
        assertThat(state.pages.map { it.id }).containsExactly(pages[0], retaken).inOrder()
        assertThat(state.currentPage?.id).isEqualTo(retaken)
        assertThat(state.originalPath).isEqualTo(original.absolutePath)
        assertThat(state.quad).isEqualTo(found)
    }

    @Test
    fun a_crop_being_dragged_comes_back_on_its_page_after_the_process_dies() = runTest {
        val (id, pages) = document(1)
        val handle = SavedStateHandle()
        val first = viewModel(id, pages[0], handle = handle)
        first.onAction(ReviewAction.EnterCrop)
        val dragged = Quad(Point(0.3f, 0.2f), Point(0.7f, 0.2f), Point(0.7f, 0.8f), Point(0.3f, 0.8f))
        first.onAction(ReviewAction.SetQuad(dragged))

        // The process is killed and the screen is made again over the same saved state (R02-012).
        val second = viewModel(id, pages[0], handle = handle)

        assertThat(second.uiState.value.mode).isEqualTo(ReviewMode.CROP)
        assertThat(second.uiState.value.quad).isEqualTo(dragged)
    }

    @Test
    fun a_crop_that_was_left_is_not_put_back() = runTest {
        val (id, pages) = document(1)
        val handle = SavedStateHandle()
        val first = viewModel(id, pages[0], handle = handle)
        first.onAction(ReviewAction.EnterCrop)
        first.onAction(ReviewAction.CancelCrop)

        val second = viewModel(id, pages[0], handle = handle)

        assertThat(second.uiState.value.mode).isEqualTo(ReviewMode.RESULT)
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
    fun saving_a_doubtful_crop_answers_the_notice_even_when_the_outline_did_not_move() = runTest {
        val (id, pages) = document(1)
        repository.setQuality(pages[0], QualityFlag.CROP_DOUBTFUL)
        val vm = viewModel(id, pages[0])
        assertThat(vm.uiState.value.currentPage!!.cropDoubtful).isTrue()

        vm.onAction(ReviewAction.EnterCrop)
        vm.onAction(ReviewAction.CommitCrop)

        assertThat(vm.uiState.value.currentPage!!.cropDoubtful).isFalse()
        assertThat(repository.page(pages[0])!!.cropDoubtful).isFalse()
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

        vm.onAction(ReviewAction.DeleteCurrent(trashTitle))
        assertThat(vm.uiState.value.pages.map { it.id }).containsExactly(pages[0], pages[2]).inOrder()
        // The page is in Trash by its name, not gone: the row was written before the page left its document.
        assertThat(trash.itemsOf(TrashKinds.PAGE).map { it.title }).containsExactly("Doc, page 2")

        vm.onAction(ReviewAction.Undo(vm.uiState.value.undo!!))
        assertThat(vm.uiState.value.pages.map { it.id }).containsExactly(pages[0], pages[1], pages[2]).inOrder()
        assertThat(trash.itemsOf(TrashKinds.PAGE)).isEmpty()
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
    fun a_look_chosen_just_before_a_move_is_kept_on_the_page() = runTest {
        val (id, pages) = document(2)
        val vm = viewModel(id, pages[0])

        // The slider moved, and no render has been asked for yet: the move must not reload the page's stored look over it.
        vm.onAction(ReviewAction.SetAdjustments(Adjustments(brightness = 0.2f)))
        vm.onAction(ReviewAction.MoveCurrent(1))

        assertThat(repository.page(pages[0])!!.recipe.adjust.brightness).isEqualTo(0.2f)
    }

    @Test
    fun a_look_for_all_pages_keeps_each_pages_own_clean_up_and_strokes() = runTest {
        val (id, pages) = document(2)
        val strokes = RecipeOp(RecipeOpIds.INPAINT, 1, mapOf("s" to "1"))
        repository.updateRecipe(pages[1], repository.page(pages[1])!!.recipe.copy(ops = listOf(strokes)))
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.SetFilter(FilterIds.GRAYSCALE))
        vm.onAction(ReviewAction.ApplyLookToAll)

        assertThat(repository.page(pages[0])!!.recipe.ops).isEmpty()
        assertThat(repository.page(pages[1])!!.recipe.ops).containsExactly(strokes)
        assertThat(repository.page(pages[1])!!.recipe.filter.id).isEqualTo(FilterIds.GRAYSCALE)
    }

    @Test
    fun auto_crop_again_sets_only_the_pages_the_person_did_not_crop_by_hand_and_undo_takes_it_back() = runTest {
        val (id, pages) = document(2)
        val byHand = Quad(Point(0.3f, 0.3f), Point(0.7f, 0.3f), Point(0.7f, 0.7f), Point(0.3f, 0.7f))
        repository.updateRecipe(pages[1], repository.page(pages[1])!!.recipe.copy(quad = byHand))
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.AutoCropUntouched)

        assertThat(repository.page(pages[0])!!.recipe.quad).isEqualTo(found)
        assertThat(repository.page(pages[0])!!.recipe.capturedQuad).isEqualTo(found)
        assertThat(repository.page(pages[1])!!.recipe.quad).isEqualTo(byHand)
        assertThat(vm.uiState.value.cropCheckFound).isEqualTo(1)

        vm.uiState.value.undo!!.undo()

        assertThat(repository.page(pages[0])!!.recipe.quad).isEqualTo(captured)
        assertThat(repository.page(pages[1])!!.recipe.quad).isEqualTo(byHand)
    }

    @Test
    fun auto_crop_again_onto_a_far_outline_has_the_automatic_turn_judged_again_and_keeps_a_turn_the_person_made() = runTest {
        // R02-007: the same rule as a crop drawn by hand (S5-007). The model's turn was for the old outline.
        val (id, pages) = document(2)
        repository.updateRecipe(
            pages[0],
            repository.page(pages[0])!!.recipe.copy(rotation = 90, rotationSource = RotationSource.AUTO, orientationChecked = true),
        )
        repository.updateRecipe(
            pages[1],
            repository.page(pages[1])!!.recipe.copy(rotation = 90, rotationSource = RotationSource.USER, orientationChecked = true),
        )
        detection = Detection(moved, 0.9f, DetectionSource.ML)
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.AutoCropUntouched)

        val automatic = repository.page(pages[0])!!.recipe
        assertThat(automatic.quad).isEqualTo(moved)
        assertThat(automatic.rotation).isEqualTo(0)
        assertThat(automatic.orientationChecked).isFalse()
        val chosen = repository.page(pages[1])!!.recipe
        assertThat(chosen.quad).isEqualTo(moved)
        assertThat(chosen.rotation).isEqualTo(90)
    }

    @Test
    fun a_page_picked_in_check_the_crops_opens_straight_in_the_crop_editor() = runTest {
        // R02-013: "Tap a page to adjust it" lands on that page's corners, not on its result one tap away from them.
        val (id, pages) = document(3)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.ShowCropCheck(true))

        vm.onAction(ReviewAction.CropPage(2))

        val shown = vm.uiState.value
        assertThat(shown.cropCheckOpen).isFalse()
        assertThat(shown.currentPage!!.id).isEqualTo(pages[2])
        assertThat(shown.isCropping).isTrue()
        assertThat(shown.quad).isEqualTo(captured)
        assertThat(shown.edgesSearched).isTrue()
    }

    @Test
    fun auto_crop_again_says_it_is_running_only_while_it_runs() = runTest {
        val (id, pages) = document(2)
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.AutoCropUntouched)

        assertThat(vm.uiState.value.cropCheckRunning).isFalse()
        assertThat(vm.uiState.value.cropCheckFound).isEqualTo(2)
    }

    @Test
    fun the_crop_counts_as_changed_only_while_its_corners_differ_from_the_stored_crop() = runTest {
        // R02-004: Back asks before dropping a crop only when there is something to drop.
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.EnterCrop)
        assertThat(vm.uiState.value.cropChanged).isFalse()

        vm.onAction(ReviewAction.SetQuad(moved))
        assertThat(vm.uiState.value.cropChanged).isTrue()

        // Keep, the sheet's safe answer, is the editor's Done.
        vm.onAction(ReviewAction.CommitCrop)
        assertThat(vm.uiState.value.cropChanged).isFalse()
        assertThat(repository.page(pages[0])!!.recipe.quad).isEqualTo(moved)
    }

    @Test
    fun discarding_a_changed_crop_puts_the_stored_one_back() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterCrop)
        vm.onAction(ReviewAction.SetQuad(moved))

        vm.onAction(ReviewAction.CancelCrop)

        assertThat(vm.uiState.value.isCropping).isFalse()
        assertThat(vm.uiState.value.quad).isEqualTo(captured)
        assertThat(repository.page(pages[0])!!.recipe.quad).isEqualTo(captured)
    }

    @Test
    fun recropping_a_little_keeps_the_automatic_turn() {
        val recipe = Recipe(quad = captured, capturedQuad = captured, rotation = 90, orientationChecked = true)
        val nudged = Quad(Point(0.12f, 0.1f), Point(0.9f, 0.1f), Point(0.9f, 0.9f), Point(0.1f, 0.9f))

        val next = recropped(recipe, nudged)

        assertThat(next.quad).isEqualTo(nudged)
        assertThat(next.rotation).isEqualTo(90)
        assertThat(next.orientationChecked).isTrue()
    }

    @Test
    fun a_paper_size_is_offered_for_undo_as_a_paper_change_not_a_crop() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.SetPaper(app.openscanner.core.model.PageSize(preset = app.openscanner.core.model.PaperPreset.A4)))

        assertThat(vm.uiState.value.undo!!.operation).isEqualTo(UndoToken.Operation.PAPER)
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
    fun a_page_read_like_another_alphabet_offers_its_language_and_no_retake() = runTest {
        // What the Latin model read on a photographed Persian price list (A3-010): unsure lines of letters mixed with digits.
        val (id, pages) = document(1)
        val lines = listOf(
            listOf("Ulay" to 0.55f, "FF,900" to 0.6f, "54590" to 0.58f),
            listOf("olay" to 0.52f, "P,159." to 0.57f),
            listOf("A/PF" to 0.54f, "ulp" to 0.6f, "VA4" to 0.5f),
        ).mapIndexed { index, words ->
            OcrLine(
                words.map { (text, confidence) ->
                    OcrWord(
                        text,
                        listOf(Point(0.1f, 0.1f), Point(0.2f, 0.1f), Point(0.2f, 0.12f), Point(0.1f, 0.12f)),
                        confidence,
                        lineIndex = index,
                    )
                },
            )
        }
        val file = temp.store.ocrFile(id, pages[0])
        file.parentFile?.mkdirs()
        file.writeText(OcrDocumentCodec.encode(OcrPageResult(pages[0].value, lines, "en", "test", "1", sharpness = 0.6f)))

        val vm = viewModel(id, pages[0])

        assertThat(vm.uiState.value.otherScriptSuggested).isTrue()
        assertThat(vm.uiState.value.retakeSuggested).isFalse()

        vm.onAction(ReviewAction.DismissRetake)

        assertThat(vm.uiState.value.otherScriptSuggested).isFalse()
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

    @Test
    fun the_summary_comes_after_the_last_page_and_saves_the_name_the_person_typed() = runTest {
        val (id, _) = document(2)
        val vm = viewModel(id, null)
        assertThat(vm.uiState.value.title).isEqualTo("Doc")

        vm.onAction(ReviewAction.ShowSummary)
        assertThat(vm.uiState.value.summaryOpen).isTrue()
        assertThat(vm.uiState.value.pageCount).isEqualTo(2)

        vm.onAction(ReviewAction.SetTitle("Invoice March"))
        var saved = false
        vm.commitAndExit { saved = true }

        assertThat(saved).isTrue()
        assertThat(repository.document(id)!!.title).isEqualTo("Invoice March")
    }

    @Test
    fun a_blank_name_keeps_the_name_the_document_had() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.SetTitle("   "))
        vm.commitAndExit {}

        assertThat(repository.document(id)!!.title).isEqualTo("Doc")
    }

    @Test
    fun the_summary_shows_the_folder_and_choosing_one_moves_the_document_into_it() = runTest {
        val (id, _) = document(1)
        val folder = folders.create("Tax 2026", parent = null).getOrNull()!!
        val vm = viewModel(id, null)
        assertThat(vm.uiState.value.folder).isNull()
        assertThat(vm.uiState.value.folders.map { it.name }).containsExactly("Tax 2026")

        vm.onAction(ReviewAction.SetFolder(folder.id))

        assertThat(vm.uiState.value.folder?.name).isEqualTo("Tax 2026")
        assertThat(repository.document(id)!!.folder).isEqualTo(folder.id)
    }

    @Test
    fun a_look_chosen_on_one_page_is_kept_by_that_page_and_not_the_next() = runTest {
        val (id, pages) = document(2)
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.SetFilter(FilterIds.BLACK_AND_WHITE))
        vm.onAction(ReviewAction.SelectPage(1))

        assertThat(repository.page(pages[0])!!.recipe.filter.id).isEqualTo(FilterIds.BLACK_AND_WHITE)
        assertThat(repository.page(pages[1])!!.recipe.filter.id).isNotEqualTo(FilterIds.BLACK_AND_WHITE)
        assertThat(vm.uiState.value.filter.id).isNotEqualTo(FilterIds.BLACK_AND_WHITE)
    }

    @Test
    fun use_on_all_pages_gives_every_page_the_look_on_the_screen_behind_one_undo() = runTest {
        val (id, pages) = document(3)
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.SetFilter(FilterIds.GRAYSCALE))
        vm.onAction(ReviewAction.ApplyLookToAll)

        assertThat(vm.uiState.value.pages.map { it.recipe.filter.id }).containsExactly(
            FilterIds.GRAYSCALE,
            FilterIds.GRAYSCALE,
            FilterIds.GRAYSCALE,
        ).inOrder()
        assertThat(vm.uiState.value.undo!!.operation).isEqualTo(UndoToken.Operation.FILTER)
    }

    @Test
    fun the_crop_says_no_edges_only_after_the_detector_has_looked_and_found_none() = runTest {
        val (id, pages) = document(1)
        detection = null
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.EnterCrop)

        assertThat(vm.uiState.value.edgesSearched).isTrue()
        assertThat(vm.uiState.value.detectedQuad).isNull()
    }

    @Test
    fun a_new_render_supersedes_the_one_running_and_two_never_run_at_once() = runTest {
        // R.fixA1: each switch asked for a full render and none was cancelled, so three or four ran side by side on a two-core
        // phone and the screen stopped answering. A pass here behaves like the native one: once started, it runs to its end.
        val (id, pages) = document(1)
        val gate = CompletableDeferred<Unit>()
        var running = 0
        var most = 0
        val pass = object : PipelineStep {
            // A look step ("filter" is one of the steps after the straightened stage, S5-008): the straightened stage is cached
            // across look changes, so only a look step is run again by a change of the sliders.
            override val id = "filter"

            override suspend fun process(input: StepInput): OsResult<StepOutput> {
                running++
                most = maxOf(most, running)
                // Only a page with a look waits, so the plain renders of the swatches and the live preview pass straight through.
                if (!input.recipe.adjust.isDefault) withContext(NonCancellable) { gate.await() }
                running--
                return OsResult.success(StepOutput(input.jpeg + byteArrayOf(1), 10, 20))
            }
        }
        val vm = viewModel(id, pages[0], PageRenderer(temp.store, RenderPipeline(listOf(pass)), dispatchers))

        vm.onAction(ReviewAction.SetAdjustments(Adjustments(paperWhitening = true)))
        vm.onAction(ReviewAction.Render)
        vm.onAction(ReviewAction.SetAdjustments(Adjustments(paperWhitening = true, whiteBalance = true)))
        vm.onAction(ReviewAction.Render)

        // The second waits for the first's pass to end instead of starting beside it.
        assertThat(most).isEqualTo(1)
        assertThat(vm.uiState.value.rendering).isTrue()

        gate.complete(Unit)

        assertThat(most).isEqualTo(1)
        val state = vm.uiState.value
        assertThat(state.rendering).isFalse()
        assertThat(state.renderedLook?.second).isEqualTo(Adjustments(paperWhitening = true, whiteBalance = true))
        assertThat(repository.page(pages[0])!!.recipe.adjust).isEqualTo(Adjustments(paperWhitening = true, whiteBalance = true))
    }

    @Test
    fun reset_page_puts_the_crop_turn_look_and_clean_up_back_as_captured_and_undo_brings_them_back() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterCrop)
        vm.onAction(ReviewAction.SetQuad(found))
        vm.onAction(ReviewAction.CommitCrop)
        vm.onAction(ReviewAction.RotateClockwise)
        vm.onAction(ReviewAction.SetFilter(FilterIds.GRAYSCALE))
        vm.onAction(ReviewAction.SetAdjustments(Adjustments(brightness = 0.2f)))
        vm.onAction(ReviewAction.Render)

        vm.onAction(ReviewAction.ResetPage)

        val recipe = repository.page(pages[0])!!.recipe
        assertThat(recipe.quad).isEqualTo(captured)
        assertThat(recipe.rotation).isEqualTo(0)
        assertThat(recipe.filter.id).isEqualTo(FilterIds.AUTO)
        assertThat(recipe.adjust.isDefault).isTrue()
        assertThat(vm.uiState.value.quad).isEqualTo(captured)
        assertThat(vm.uiState.value.filter.id).isEqualTo(FilterIds.AUTO)
        assertThat(vm.uiState.value.adjustments.isDefault).isTrue()

        vm.onAction(ReviewAction.Undo(vm.uiState.value.undo!!))
        assertThat(repository.page(pages[0])!!.recipe.rotation).isEqualTo(90)
        assertThat(repository.page(pages[0])!!.recipe.filter.id).isEqualTo(FilterIds.GRAYSCALE)
    }

    @Test
    fun leaving_a_page_with_no_detected_edges_records_no_crop_the_person_did_not_make() = runTest {
        val (id, pages) = document(2)
        // An imported picture: no edges were found, so the recipe holds no quad at all.
        repository.updateRecipe(pages[0], Recipe(quad = null, capturedQuad = null))
        val vm = viewModel(id, pages[0])

        vm.onAction(ReviewAction.SelectPage(1))

        assertThat(vm.uiState.value.undo).isNull()
        assertThat(repository.page(pages[0])!!.recipe.quad).isNull()
    }

    @Test
    fun an_imported_document_is_marked_so_a_doubtful_grade_suggests_checking_the_crop() = runTest {
        val (imported, _) = document(1, SourceMode.IMPORT)
        val (camera, _) = document(1)

        assertThat(viewModel(imported, null).uiState.value.imported).isTrue()
        assertThat(viewModel(camera, null).uiState.value.imported).isFalse()
    }

    @Test
    fun a_large_recrop_judges_the_turn_the_model_gave_the_old_outline_again() = runTest {
        val (id, pages) = document(1)
        repository.updateRecipe(
            pages[0],
            Recipe(quad = captured, capturedQuad = captured, rotation = 90, orientationChecked = true, textTurnChecked = true),
        )
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterCrop)
        vm.onAction(ReviewAction.SetQuad(moved))

        vm.onAction(ReviewAction.CommitCrop)

        val recipe = repository.page(pages[0])!!.recipe
        assertThat(recipe.quad).isEqualTo(moved)
        assertThat(recipe.rotation).isEqualTo(0)
        assertThat(recipe.orientationChecked).isFalse()
        assertThat(recipe.textTurnChecked).isFalse()
    }

    @Test
    fun a_turn_the_person_made_survives_a_large_recrop() = runTest {
        val (id, pages) = document(1)
        repository.updateRecipe(
            pages[0],
            Recipe(
                quad = captured,
                capturedQuad = captured,
                rotation = 90,
                rotationSource = RotationSource.USER,
                orientationChecked = true,
            ),
        )
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterCrop)
        vm.onAction(ReviewAction.SetQuad(moved))

        vm.onAction(ReviewAction.CommitCrop)

        val recipe = repository.page(pages[0])!!.recipe
        assertThat(recipe.quad).isEqualTo(moved)
        assertThat(recipe.rotation).isEqualTo(90)
        assertThat(recipe.orientationChecked).isTrue()
    }

    @Test
    fun a_small_nudge_of_the_crop_keeps_the_turn() = runTest {
        val (id, pages) = document(1)
        repository.updateRecipe(pages[0], Recipe(quad = captured, capturedQuad = captured, rotation = 90, orientationChecked = true))
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.EnterCrop)
        vm.onAction(ReviewAction.SetQuad(captured.copy(topLeft = Point(0.11f, 0.11f))))

        vm.onAction(ReviewAction.CommitCrop)

        val recipe = repository.page(pages[0])!!.recipe
        assertThat(recipe.rotation).isEqualTo(90)
        assertThat(recipe.orientationChecked).isTrue()
    }

    @Test
    fun choosing_a_look_leaves_the_sliders_where_the_person_put_them() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.SetAdjustments(Adjustments(brightness = 0.2f)))

        // Receipt and Lighten each implied sliders before (S6-D03); a look is its filter alone now.
        vm.onAction(ReviewAction.SetFilter(FilterIds.RECEIPT))
        assertThat(vm.uiState.value.filter).isEqualTo(FilterRef(FilterIds.RECEIPT))
        assertThat(vm.uiState.value.adjustments).isEqualTo(Adjustments(brightness = 0.2f))

        vm.onAction(ReviewAction.SetAdjustments(Adjustments()))
        vm.onAction(ReviewAction.SetFilter(FilterIds.LIGHTEN))
        assertThat(vm.uiState.value.adjustments).isEqualTo(Adjustments())
    }

    @Test
    fun a_settled_render_makes_a_swatch_for_every_look_of_the_crop() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])

        advanceTimeBy(1_000)
        runCurrent()

        val swatches = vm.uiState.value.swatches
        assertThat(swatches?.pageId).isEqualTo(pages[0])
        assertThat(swatches?.files?.keys).containsExactlyElementsIn(FilterRegistry.defaults().all.map { it.id })
        assertThat(swatches!!.files.values.all { File(it).length() > 0 }).isTrue()
    }

    @Test
    fun a_look_change_makes_no_new_swatches() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        advanceTimeBy(1_000)
        runCurrent()
        val before = vm.uiState.value.swatches

        vm.onAction(ReviewAction.SetFilter(FilterIds.RECEIPT))
        vm.onAction(ReviewAction.Render)
        advanceTimeBy(1_000)
        runCurrent()

        assertThat(vm.uiState.value.swatches).isSameInstanceAs(before)
    }

    @Test
    fun a_new_crop_makes_swatches_of_the_new_crop_and_not_the_old_ones() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        advanceTimeBy(1_000)
        runCurrent()
        val before = vm.uiState.value.swatches!!.files

        vm.onAction(ReviewAction.EnterCrop)
        vm.onAction(ReviewAction.SetQuad(moved))
        vm.onAction(ReviewAction.CommitCrop)
        advanceTimeBy(1_000)
        runCurrent()

        val after = vm.uiState.value.swatches!!.files
        assertThat(after.keys).containsExactlyElementsIn(before.keys)
        assertThat(after.values).containsNoneIn(before.values)
    }

    @Test
    fun a_look_change_warps_the_page_once_and_draws_the_same_bytes_as_a_full_render() = runTest {
        val (id, pages) = document(1)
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
                OsResult.success(StepOutput(input.jpeg + "look:${input.recipe.filter.id}".encodeToByteArray(), 10, 20))
        }
        val pipeline = RenderPipeline(listOf(warp, look))
        val vm = viewModel(id, pages[0], renderer = PageRenderer(temp.store, pipeline, dispatchers))

        // The swatch preview of the look may straighten the page on its own; the count is taken after it, so only the full render is judged.
        vm.onAction(ReviewAction.SetFilter(FilterIds.GRAYSCALE))
        val warpedBefore = warps
        vm.onAction(ReviewAction.Render)

        assertThat(warps).isEqualTo(warpedBefore)
        val page = repository.page(pages[0])!!
        assertThat(page.recipe.filter.id).isEqualTo(FilterIds.GRAYSCALE)
        val expected = pipeline.run(StepInput(File(page.originalPath).readBytes(), page, page.recipe)).jpeg
        assertThat(File(vm.uiState.value.resultPath!!).readBytes()).isEqualTo(expected)
    }

    @Test
    fun a_turn_the_pipeline_writes_while_the_screen_is_open_is_drawn_and_the_sliders_are_kept() = runTest {
        val (id, pages) = document(1)
        val vm = viewModel(id, pages[0])
        vm.onAction(ReviewAction.SetAdjustments(Adjustments(brightness = 0.2f)))

        // What the orientation step writes after the screen has read the page.
        val stored = repository.page(pages[0])!!.recipe
        repository.updateRecipe(pages[0], stored.copy(rotation = 90), touch = false)
        runCurrent()

        assertThat(vm.uiState.value.currentPage!!.recipe.rotation).isEqualTo(90)
        assertThat(vm.uiState.value.adjustments).isEqualTo(Adjustments(brightness = 0.2f))
    }
}
