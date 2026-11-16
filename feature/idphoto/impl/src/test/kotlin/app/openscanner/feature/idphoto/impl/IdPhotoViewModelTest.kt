// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.idphoto.impl

import androidx.lifecycle.SavedStateHandle
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.idphoto.IdPhotoExporter
import app.openscanner.core.domain.idphoto.IdPhotoGeometry
import app.openscanner.core.domain.idphoto.IdPhotoMaker
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.domain.imaging.PipelineStep
import app.openscanner.core.domain.imaging.RenderPipeline
import app.openscanner.core.domain.imaging.StepInput
import app.openscanner.core.domain.imaging.StepOutput
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.presets.IdPhotoPresets
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.nio.ByteBuffer

/** The ID photo screen's rules with the real maker, repository and view model over fake tables (M1 1.20-02). */
@OptIn(ExperimentalCoroutinesApi::class)
class IdPhotoViewModelTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }

    private object RawCodec : PixelCodec {
        override fun decode(jpeg: ByteArray): PixelImage? {
            if (jpeg.size < 8) return null
            val buffer = ByteBuffer.wrap(jpeg)
            val w = buffer.int
            val h = buffer.int
            return runCatching { PixelImage(w, h, jpeg.copyOfRange(8, jpeg.size)) }.getOrNull()
        }

        override fun encode(image: PixelImage, quality: Int): ByteArray {
            val buffer = ByteBuffer.allocate(8 + image.rgb.size).putInt(image.width).putInt(image.height)
            return buffer.put(image.rgb).array()
        }
    }

    private val identity = object : PipelineStep {
        override val id = "warp"

        override suspend fun process(input: StepInput): OsResult<StepOutput> {
            val image = RawCodec.decode(input.jpeg)!!
            return OsResult.success(StepOutput(input.jpeg, image.width, image.height))
        }
    }

    private val maker by lazy {
        IdPhotoMaker(
            repository,
            PageRenderer(temp.store, RenderPipeline(listOf(identity)), dispatchers),
            RawCodec,
            IdPhotoExporter(RawCodec, dispatchers),
            temp.store,
            dispatchers,
        )
    }

    @Before
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun resetMain() = Dispatchers.resetMain()

    private suspend fun page(): Pair<DocumentId, PageId> {
        val document = repository.create(title = "Selfie", isDraft = false)
        val id = Ids.page()
        val image = PixelImage.filled(600, 800, 230, 232, 236)
        for (y in 200 until 460) for (x in 220 until 380) image.set(x, y, 224, 172, 140)
        val file = temp.store.originalFile(document.id, id).apply {
            parentFile?.mkdirs()
            writeBytes(RawCodec.encode(image, 95))
        }
        repository.addPage(document.id, file.absolutePath, "h", "capture", pageId = id, width = 600, height = 800)
        return document.id to id
    }

    private suspend fun viewModel(): IdPhotoViewModel {
        val (document, id) = page()
        return IdPhotoViewModel(document, id, SavedStateHandle(), maker)
    }

    @Test
    fun it_opens_on_the_first_preset_with_the_picture_loaded_and_a_frame_in_the_picture() = runTest {
        val vm = viewModel()
        val state = vm.uiState.value

        assertThat(state.loading).isFalse()
        assertThat(state.sourceWidth).isEqualTo(600)
        assertThat(state.preset).isEqualTo(IdPhotoPresets.all.first())
        val crop = state.crop!!
        assertThat(crop.width / crop.height).isWithin(1e-3f).of(state.preset!!.aspect)
        assertThat(state.step).isEqualTo(IdPhotoStep.FRAME)
    }

    @Test
    fun moving_zooming_and_choosing_a_preset_change_the_frame_and_stay_inside_their_limits() = runTest {
        val vm = viewModel()
        val before = vm.uiState.value.crop!!

        vm.onAction(IdPhotoAction.Zoom(2f))
        assertThat(vm.uiState.value.crop!!.height).isWithin(1e-2f).of(before.height / 2f)

        vm.onAction(IdPhotoAction.Move(5f, -5f))
        assertThat(vm.uiState.value.centreX).isEqualTo(1f)
        assertThat(vm.uiState.value.centreY).isEqualTo(0f)

        repeat(40) { vm.onAction(IdPhotoAction.Zoom(2f)) }
        // Forty doublings reach the ceiling, which is the geometry's limit (raised from 8 for faces framed from their box), and stop there.
        assertThat(vm.uiState.value.zoom).isWithin(1e-3f).of(IdPhotoGeometry.MAX_ZOOM)

        vm.onAction(IdPhotoAction.SelectPreset("canada_passport"))
        assertThat(vm.uiState.value.preset!!.id).isEqualTo("canada_passport")
        vm.onAction(IdPhotoAction.SelectPreset("no_such_preset"))
        assertThat(vm.uiState.value.preset!!.id).isEqualTo("canada_passport")
    }

    @Test
    fun the_frame_draws_the_chosen_background_before_make() = runTest {
        val vm = viewModel()

        vm.onAction(IdPhotoAction.SetBackground(BackgroundOption.WHITE))
        // The preview is made off the main thread, so the test waits for it to reach the state (R11b-007).
        val shown = vm.uiState.first { it.framePreview?.background == BackgroundOption.WHITE }.framePreview!!

        assertThat(shown.presetId).isEqualTo(vm.uiState.value.presetId)
        assertThat(shown.image.width).isAtMost(1024)
    }

    @Test
    fun the_preset_background_sheet_and_placement_come_back_with_the_handle_after_a_process_death() = runTest {
        val (document, id) = page()
        val handle = SavedStateHandle()
        val first = IdPhotoViewModel(document, id, handle, maker)
        first.onAction(IdPhotoAction.SelectPreset("canada_passport"))
        first.onAction(IdPhotoAction.SetBackground(BackgroundOption.LIGHT_BLUE))
        first.onAction(IdPhotoAction.SetSheet(SheetOption.A4))
        first.onAction(IdPhotoAction.Zoom(2f))
        first.onAction(IdPhotoAction.Move(0.1f, 0f))
        val kept = first.uiState.value

        // A new ViewModel on the same handle is what the process death leaves behind: the choices come back, and the placement too.
        val after = IdPhotoViewModel(document, id, handle, maker)
        val restored = after.uiState.value
        assertThat(restored.presetId).isEqualTo("canada_passport")
        assertThat(restored.background).isEqualTo(BackgroundOption.LIGHT_BLUE)
        assertThat(restored.sheet).isEqualTo(SheetOption.A4)
        assertThat(restored.zoom).isEqualTo(kept.zoom)
        assertThat(restored.centreX).isEqualTo(kept.centreX)
        assertThat(restored.centreY).isEqualTo(kept.centreY)
    }

    @Test
    fun making_the_photo_moves_to_the_result_with_its_size_and_the_sheet() = runTest {
        val vm = viewModel()
        vm.onAction(IdPhotoAction.SelectPreset("uk_passport"))
        vm.onAction(IdPhotoAction.SetSheet(SheetOption.FOUR_BY_SIX))
        vm.onAction(IdPhotoAction.SetBackground(BackgroundOption.KEEP))

        vm.onAction(IdPhotoAction.Make)

        val state = vm.uiState.value
        assertThat(state.step).isEqualTo(IdPhotoStep.RESULT)
        val outcome = state.outcome!!
        assertThat(outcome.widthPx).isEqualTo(413)
        assertThat(outcome.heightPx).isEqualTo(531)
        assertThat(outcome.copies).isEqualTo(8)
        assertThat(outcome.sheetPath).isNotNull()
        assertThat(outcome.backgroundReplaced).isFalse()
        assertThat(java.io.File(outcome.photoPath).isFile).isTrue()
        // Kilobytes are counted up, as a form's limit is: never shown under the file's true size.
        assertThat(outcome.kilobytes).isEqualTo(((java.io.File(outcome.photoPath).length() + 1023L) / 1024L).toInt())

        vm.onAction(IdPhotoAction.BackToFrame)
        assertThat(vm.uiState.value.step).isEqualTo(IdPhotoStep.FRAME)
    }

    @Test
    fun no_sheet_means_no_sheet_file() = runTest {
        val vm = viewModel()
        vm.onAction(IdPhotoAction.SetSheet(SheetOption.NONE))

        vm.onAction(IdPhotoAction.Make)

        assertThat(vm.uiState.value.outcome!!.sheetPath).isNull()
    }

    @Test
    fun saving_files_a_document_once() = runTest {
        val vm = viewModel()
        vm.onAction(IdPhotoAction.Make)

        vm.onAction(IdPhotoAction.SaveToLibrary("ID photo"))
        val saved = vm.uiState.value.savedDocument

        assertThat(saved).isNotNull()
        assertThat(vm.uiState.value.message).isEqualTo(IdPhotoMessage.SAVED)
        assertThat(repository.pages(saved!!)).isNotEmpty()
        val count = repository.pages(saved).size

        vm.onAction(IdPhotoAction.SaveToLibrary("ID photo"))
        assertThat(repository.pages(saved)).hasSize(count)
        vm.onAction(IdPhotoAction.MessageShown)
        assertThat(vm.uiState.value.message).isNull()
    }

    /** An encoder that fails the way a native codec out of memory does: it throws. */
    private object BrokenCodec : PixelCodec {
        override fun decode(jpeg: ByteArray): PixelImage? = RawCodec.decode(jpeg)

        override fun encode(image: PixelImage, quality: Int): ByteArray = throw IllegalStateException("encoder fault")
    }

    @Test
    fun a_make_that_throws_inside_the_maker_says_so_and_can_be_tried_again() = runTest {
        val (document, id) = page()
        val broken = IdPhotoMaker(
            repository,
            PageRenderer(temp.store, RenderPipeline(listOf(identity)), dispatchers),
            RawCodec,
            IdPhotoExporter(BrokenCodec, dispatchers),
            temp.store,
            dispatchers,
        )
        val vm = IdPhotoViewModel(document, id, SavedStateHandle(), broken)
        vm.onAction(IdPhotoAction.SelectPreset("canada_passport"))

        vm.onAction(IdPhotoAction.Make)

        val state = vm.uiState.value
        assertThat(state.working).isFalse()
        assertThat(state.message).isEqualTo(IdPhotoMessage.COULD_NOT_MAKE)
        assertThat(state.step).isEqualTo(IdPhotoStep.FRAME)
        assertThat(state.outcome).isNull()
    }

    @Test
    fun a_page_that_cannot_be_read_says_so() = runTest {
        val document = repository.create(title = "Gone", isDraft = false)
        val vm = IdPhotoViewModel(document.id, Ids.page(), SavedStateHandle(), maker)

        assertThat(vm.uiState.value.loading).isFalse()
        assertThat(vm.uiState.value.message).isEqualTo(IdPhotoMessage.COULD_NOT_READ)
        assertThat(vm.uiState.value.crop).isNull()
    }
}
