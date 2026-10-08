// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.imaging.StillGeometry
import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionSource
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.engine.imaging.DocumentDetector
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode
import app.openscanner.feature.camera.impl.facade.CapturedStill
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
 * The capture session with a real repository over fake tables and a fake camera (M1 1.3-02, 1.3-04).
 *
 * What is real: the view model, the persistence, the repository, the file store (a temporary directory) and
 * the geometry. What is replaced: the camera, and the detector, which here reports a page at a known place
 * so the test can say exactly where the saved quad must land.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CameraViewModelTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val page = Quad(Point(0.2f, 0.1f), Point(0.8f, 0.1f), Point(0.8f, 0.9f), Point(0.2f, 0.9f))

    private val mode = object : ConfigOnlyCaptureMode(
        info = CaptureModeInfo(
            id = "document",
            titleKey = "capture_mode_document",
            defaultFilterId = "auto",
            defaultDocType = DocumentType.DOCUMENT,
            sourceMode = SourceMode.DOCUMENT,
        ),
    ) {}

    private val detector = object : DocumentDetector {
        override val source = DetectionSource.ML
        var answer: Detection = Detection(page, 0.9f, DetectionSource.ML)
        override suspend fun detect(frame: LumaImage): Detection = answer
    }

    @Before
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun resetMain() = Dispatchers.resetMain()

    private class Rig(
        val viewModel: CameraViewModel,
        val facade: FakeCameraFacade,
        val repository: DocumentRepository,
    )

    private fun rig(): Rig {
        val store = FakeDocumentStore()
        val dispatchers = TestDispatchers(eager = true)
        val repository = DocumentRepository(
            documents = store.documents,
            pages = store.pages,
            versions = store.versions,
            fileStore = temp.store,
            dispatchers = dispatchers,
        )
        val facade = FakeCameraFacade()
        val viewModel = CameraViewModel(
            persistence = CapturePersistence(repository, temp.store, dispatchers),
            repository = repository,
            actions = DocumentActions(repository, dispatchers),
            modes = CaptureModeRegistry(listOf(mode)),
            facade = facade,
            detectors = DetectorRegistry(listOf(detector), preferMl = true),
            requestedModeId = null,
            sessionTitle = "Test",
            analysisContext = Dispatchers.Unconfined,
        )
        return Rig(viewModel, facade, repository)
    }

    private fun frame(viewModel: CameraViewModel): LumaImage {
        val buffer = viewModel.framePool.acquire()!!
        return app.openscanner.engine.imaging.LumaFrames.copyUpright(
            plane = java.nio.ByteBuffer.wrap(ByteArray(64 * 48) { 128.toByte() }),
            width = 64, height = 48, rowStride = 64, pixelStride = 1,
            crop = app.openscanner.engine.imaging.CropRect(0, 0, 64, 48),
            rotationDegrees = 0, out = buffer,
        )
    }

    @Test
    fun a_detected_page_becomes_the_outline() = runTest {
        val rig = rig()
        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        assertThat(rig.viewModel.uiState.value.detectedQuad).isEqualTo(page)
    }

    @Test
    fun the_outline_clears_after_the_page_stays_missing() = runTest {
        val rig = rig()
        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        detector.answer = Detection.fullFrame()
        repeat(6) { rig.viewModel.onAnalysisFrame(frame(rig.viewModel)) }
        assertThat(rig.viewModel.uiState.value.detectedQuad).isNull()
    }

    @Test
    fun a_processed_frame_goes_back_to_the_pool() = runTest {
        val rig = rig()
        repeat(20) { rig.viewModel.onAnalysisFrame(frame(rig.viewModel)) }
        // 20 frames through a pool of three: only possible if each one is released after it is used.
        assertThat(rig.viewModel.framePool.acquire()).isNotNull()
    }

    @Test
    fun the_shutter_saves_the_detected_page_as_the_crop_in_the_upright_still() = runTest {
        val rig = rig()
        rig.facade.stillToReturn = CapturedStill(
            jpeg = byteArrayOf(1, 2, 3), width = 4000, height = 3000, rotationDegrees = 90,
            cropLeft = 500, cropTop = 0, cropRight = 3500, cropBottom = 3000,
        )
        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        rig.viewModel.onAction(CameraAction.Shutter)

        val saved = rig.viewModel.uiState.value.session!!.pages.single()
        val recipe = rig.repository.page(saved.id)!!.recipe
        val viewport = StillGeometry.uprightViewport(4000, 3000, 500, 0, 3500, 3000, 90)
        assertThat(recipe.quad).isEqualTo(StillGeometry.toStill(page, viewport))
        // The page records the upright size: a quarter turn swaps the sensor's width and height.
        assertThat(saved.width).isEqualTo(3000)
        assertThat(saved.height).isEqualTo(4000)
    }

    @Test
    fun with_no_page_found_the_crop_is_what_the_viewfinder_showed() = runTest {
        val rig = rig()
        detector.answer = Detection.fullFrame()
        rig.facade.stillToReturn = CapturedStill(
            jpeg = byteArrayOf(1), width = 4000, height = 3000, rotationDegrees = 0,
            cropLeft = 500, cropTop = 0, cropRight = 3500, cropBottom = 3000,
        )
        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        rig.viewModel.onAction(CameraAction.Shutter)

        val saved = rig.viewModel.uiState.value.session!!.pages.single()
        val quad = rig.repository.page(saved.id)!!.recipe.quad!!
        assertThat(quad.topLeft.x).isWithin(1e-5f).of(0.125f)
        assertThat(quad.bottomRight.x).isWithin(1e-5f).of(0.875f)
    }
}
