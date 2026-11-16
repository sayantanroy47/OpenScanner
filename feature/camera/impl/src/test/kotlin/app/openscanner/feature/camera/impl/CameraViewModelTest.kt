// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import app.openscanner.core.data.barcode.BarcodeHistory
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.trash.PageTrash
import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.datastore.camera.CameraModeSettings
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.imaging.CheckedOutline
import app.openscanner.core.domain.imaging.StillGeometry
import app.openscanner.core.domain.stack.Duplex
import app.openscanner.core.domain.stack.SeparatorSheet
import app.openscanner.core.model.CameraState
import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeTrashItemDao
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.testSealedText
import app.openscanner.core.testing.trashOver
import app.openscanner.engine.barcode.BarcodeDecoder
import app.openscanner.engine.barcode.BarcodeValue
import app.openscanner.engine.barcode.Symbology
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionSource
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.engine.imaging.DocumentDetector
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode
import app.openscanner.feature.camera.contract.TextGrabOutcome
import app.openscanner.feature.camera.contract.TextGrabber
import app.openscanner.feature.camera.impl.facade.CapturedStill
import app.openscanner.feature.camera.impl.facade.LensOption
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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

    /** What the mode saw when it was told about a capture: the page count and the last page's id. */
    private val seenByMode = mutableListOf<Pair<Int, PageId>>()

    private val mode = object : ConfigOnlyCaptureMode(
        info = CaptureModeInfo(
            id = "document",
            titleKey = "capture_mode_document",
            defaultFilterId = "auto",
            defaultDocType = DocumentType.DOCUMENT,
            sourceMode = SourceMode.DOCUMENT,
        ),
    ) {
        override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
            seenByMode += context.pageCount to context.lastPageId()
            return true
        }
    }

    private val detector = object : DocumentDetector {
        override val source = DetectionSource.ML
        var answer: Detection = Detection(page, 0.9f, DetectionSource.ML)

        /** How many frames the detector was asked about. */
        var looked = 0

        override suspend fun detect(frame: LumaImage): Detection {
            looked++
            return answer
        }

        /** When set, every page in the picture, for several-documents mode. */
        var all: List<Detection>? = null

        /** The fake can return several pages, so the registry must ask it rather than reuse the single detection. */
        override val findsSeveral: Boolean get() = true

        override suspend fun detectAll(frame: LumaImage): List<Detection> = all ?: super.detectAll(frame)
    }

    @Before
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun resetMain() = Dispatchers.resetMain()

    private class Rig(
        val viewModel: CameraViewModel,
        val facade: FakeCameraFacade,
        val repository: DocumentRepository,
        val store: FakeDocumentStore,
    )

    private val sharedStore = FakeDocumentStore()

    /** The rows of the Trash the rigs share, when a test asks for one. */
    private val trashItems = FakeTrashItemDao()

    private val receiptMode = object : ConfigOnlyCaptureMode(
        info = CaptureModeInfo(
            id = "receipt",
            titleKey = "capture_mode_receipt",
            defaultFilterId = "receipt",
            defaultDocType = DocumentType.RECEIPT,
            sourceMode = SourceMode.RECEIPT,
        ),
    ) {}

    /** A mode that reads codes, as the barcode mode does. */
    private val barcodeMode = object : ConfigOnlyCaptureMode(
        info = CaptureModeInfo(
            id = "barcode",
            titleKey = "capture_mode_barcode",
            defaultFilterId = "bw",
            defaultDocType = DocumentType.BARCODE,
            sourceMode = SourceMode.BARCODE,
            supportsAutoCapture = false,
        ),
        readsBarcodes = true,
    ) {}

    /** A mode that reads a picture and keeps nothing, as Text grab does. */
    private val textGrabMode = object : ConfigOnlyCaptureMode(
        info = CaptureModeInfo(
            id = "textgrab",
            titleKey = "capture_mode_textgrab",
            defaultFilterId = "original",
            defaultDocType = DocumentType.UNKNOWN,
            sourceMode = SourceMode.TEXT_GRAB,
            supportsAutoCapture = false,
        ),
        createsDocument = false,
    ) {}

    /** A mode that asks for the evidence note on every page, as Evidence mode does; it keeps what it was told. */
    private val evidenceMode = object : ConfigOnlyCaptureMode(
        info = CaptureModeInfo(
            id = "evidence",
            titleKey = "capture_mode_evidence",
            defaultFilterId = "original",
            defaultDocType = DocumentType.EVIDENCE,
            sourceMode = SourceMode.EVIDENCE,
        ),
    ) {
        val stamps = mutableListOf<String?>()

        override suspend fun onCaptured(
            context: app.openscanner.feature.camera.contract.CaptureContext,
            pageIndex: Int,
        ): Boolean {
            stamps += context.noteEvidence()
            return true
        }
    }

    /** What the reader finds in every frame; the test changes it to move a code in and out of view. */
    private var inView: List<BarcodeValue> = emptyList()

    private val reader = object : BarcodeDecoder {
        override suspend fun isAvailable() = true

        override suspend fun decode(luma: ByteArray, width: Int, height: Int): List<BarcodeValue> = inView
    }

    private fun code(text: String) = BarcodeValue(
        text = text,
        bytes = text.toByteArray(),
        symbology = Symbology.QR_CODE,
        corners = floatArrayOf(0.3f, 0.3f, 0.7f, 0.3f, 0.7f, 0.7f, 0.3f, 0.7f),
    )

    private fun barcodeRig(history: BarcodeHistory? = null): Rig {
        val rig = rig(
            registry = CaptureModeRegistry(listOf(mode, barcodeMode), defaultId = "document"),
            barcodes = reader,
            history = history,
        )
        rig.viewModel.onAction(CameraAction.SelectMode("barcode"))
        return rig
    }

    private fun rig(
        resume: DocumentId? = null,
        retake: PageId? = null,
        registry: CaptureModeRegistry = CaptureModeRegistry(listOf(mode)),
        barcodes: BarcodeDecoder? = null,
        history: BarcodeHistory? = null,
        textGrabber: TextGrabber? = null,
        evidence: app.openscanner.feature.camera.contract.EvidenceCapture? = null,
        analysisIntervalMillis: Long = 0,
        loadLuma: (suspend (String, Int) -> LumaImage?)? = null,
        oneDocument: Boolean = false,
        pageMoves: ((DocumentRepository) -> app.openscanner.core.domain.document.PageMoves)? = null,
        /** The Trash a deleted page and a discarded scan go to; built over the rig's repository when asked for. */
        withTrash: Boolean = false,
        /** The first run (R.12): the camera opens in Document mode with the modes out of sight. */
        firstRun: Boolean = false,
        /** Each shot waits on its crop; off for the tests about what a shot does once it is kept. */
        checkCrop: Boolean = false,
        /** The still as a picture, for the tests that reach the outline check; null keeps the real decoder (none for 3 bytes). */
        stillLuma: LumaImage? = null,
        /** Whether the outline check doubts every outline (S1-C06). */
        doubtful: Boolean = false,
        /** An outline the outline check moves every outline to, as a rescue that found another page would (S3). */
        rescueTo: Quad? = null,
        /** Where a draft's two-sided pass and its other choices are kept; a test passes one store to two view models to play a restart. */
        draftViews: DraftViewStore? = null,
        /** When set, every still's decode waits for it: the outline found behind the shutter is held until the test lets it go. */
        decodeHold: CompletableDeferred<Unit>? = null,
    ): Rig {
        val store = sharedStore
        val dispatchers = TestDispatchers(eager = true)
        val repository = DocumentRepository(
            documents = store.documents,
            pages = store.pages,
            versions = store.versions,
            fileStore = temp.store,
            dispatchers = dispatchers,
        )
        val facade = FakeCameraFacade()
        val noLoader: suspend (String, Int) -> LumaImage? = { _, _ -> null }
        val viewModel = CameraViewModel(
            loadLuma = loadLuma ?: noLoader,
            persistence = CapturePersistence(repository, temp.store, dispatchers),
            repository = repository,
            actions = DocumentActions(repository, dispatchers),
            modes = registry,
            facade = facade,
            detectors = DetectorRegistry(listOf(detector), preferMl = true),
            requestedModeId = null,
            oneDocument = oneDocument,
            resumeDocumentId = resume,
            retakePageId = retake,
            sessionTitle = "Test",
            analysisContext = Dispatchers.Unconfined,
            workContext = Dispatchers.Unconfined,
            nowMillis = { now },
            barcodes = barcodes,
            barcodeHistory = history,
            textGrabber = textGrabber,
            evidence = evidence,
            analysisIntervalMillis = analysisIntervalMillis,
            pageMoves = pageMoves?.invoke(repository),
            firstRun = firstRun,
            decodeStillLuma = { jpeg ->
                decodeHold?.await()
                stillLuma ?: decodeStillJpeg(jpeg)
            },
            refineOutline = { _, _, quad -> CheckedOutline(rescueTo ?: quad, doubtful) },
            draftViews = draftViews,
            trash = if (withTrash) {
                trashOver(repository, items = trashItems, handlers = setOf(pagesIn(repository)))
            } else {
                null
            },
        )
        facade.stillToReturn = CapturedStill(
            jpeg = byteArrayOf(1, 2, 3), width = 400, height = 300, rotationDegrees = 0,
            cropLeft = 0, cropTop = 0, cropRight = 400, cropBottom = 300,
        )
        if (!checkCrop) viewModel.onAction(CameraAction.ToggleCropCheck)
        return Rig(viewModel, facade, repository, store)
    }

    @Test
    fun a_shot_waits_on_its_crop_and_keeps_the_corners_the_person_moved() = runTest {
        val rig = rig(checkCrop = true)

        rig.viewModel.onAction(CameraAction.Shutter)

        val check = rig.viewModel.uiState.value.cropCheck!!
        // R01a-003: the shot is in the tray from the shutter, still being finished, while its crop is checked.
        assertThat(rig.viewModel.uiState.value.session!!.pages.map { it.id }).containsExactly(check.pageId)
        assertThat(rig.viewModel.uiState.value.unsettledPageIds).containsExactly(check.pageId)
        val moved = Quad(Point(0.1f, 0.1f), Point(0.9f, 0.12f), Point(0.88f, 0.9f), Point(0.12f, 0.88f))
        rig.viewModel.onAction(CameraAction.KeepCrop(moved))

        val state = rig.viewModel.uiState.value
        assertThat(state.cropCheck).isNull()
        assertThat(state.session!!.pages.map { it.id }).containsExactly(check.pageId)
        val stored = rig.repository.page(check.pageId)!!.recipe
        assertThat(stored.quad).isEqualTo(moved)
        assertThat(stored.capturedQuad).isEqualTo(check.quad)
    }

    @Test
    fun a_doubtful_outline_is_held_on_the_crop_check_even_with_the_check_turned_off() = runTest {
        // S1-C06: the outline check says the outline is probably not the page, so the shot is shown before it is kept.
        val rig = rig(checkCrop = false, stillLuma = LumaImage(64, 48, ByteArray(64 * 48)), doubtful = true)

        rig.viewModel.onAction(CameraAction.Shutter)

        val check = rig.viewModel.uiState.value.cropCheck!!
        assertThat(check.doubtful).isTrue()
        // R01a-003: the shot waits in the tray, unsettled, until the check is answered.
        assertThat(rig.viewModel.uiState.value.unsettledPageIds).containsExactly(check.pageId)
        rig.viewModel.onAction(CameraAction.KeepCrop(check.quad))
        assertThat(rig.viewModel.uiState.value.session!!.pages.map { it.id }).containsExactly(check.pageId)
        assertThat(rig.viewModel.uiState.value.unsettledPageIds).isEmpty()
    }

    @Test
    fun a_doubtful_outline_holds_a_continuous_shot_too_and_a_sure_one_does_not() = runTest {
        val doubted = rig(stillLuma = LumaImage(64, 48, ByteArray(64 * 48)), doubtful = true)
        doubted.viewModel.onAction(CameraAction.ToggleContinuous)
        doubted.viewModel.onAction(CameraAction.Shutter)
        assertThat(doubted.viewModel.uiState.value.cropCheck).isNotNull()

        val sure = rig(stillLuma = LumaImage(64, 48, ByteArray(64 * 48)), doubtful = false)
        sure.viewModel.onAction(CameraAction.ToggleContinuous)
        sure.viewModel.onAction(CameraAction.Shutter)
        assertThat(sure.viewModel.uiState.value.cropCheck).isNull()
        assertThat(sure.viewModel.uiState.value.session!!.pages).hasSize(1)
    }

    @Test
    fun a_mode_that_cuts_its_own_crop_is_never_shown_on_the_crop_check() = runTest {
        // A1-013: a book spread's halves replace the outline, so an outline adjusted on the check would be lost.
        val spread = object : ConfigOnlyCaptureMode(
            info = CaptureModeInfo(
                id = "book",
                titleKey = "capture_mode_book",
                defaultFilterId = "magic_color",
                defaultDocType = DocumentType.BOOK,
                sourceMode = SourceMode.BOOK,
            ),
        ) {
            override val cutsOwnCrop: Boolean get() = true
        }
        val rig = rig(
            registry = CaptureModeRegistry(listOf(spread)),
            checkCrop = true,
            stillLuma = LumaImage(64, 48, ByteArray(64 * 48)),
            doubtful = true,
        )

        rig.viewModel.onAction(CameraAction.Shutter)

        assertThat(rig.viewModel.uiState.value.cropCheck).isNull()
        assertThat(rig.viewModel.uiState.value.session!!.pages).hasSize(1)
    }

    @Test
    fun the_camera_s_focal_length_is_kept_on_the_page_s_recipe() = runTest {
        // S1-C05: the straighten step gives the page its true shape from it.
        val rig = rig()
        rig.facade.stillToReturn = CapturedStill(
            jpeg = byteArrayOf(1, 2, 3), width = 400, height = 300, rotationDegrees = 0,
            cropLeft = 0, cropTop = 0, cropRight = 400, cropBottom = 300, focalOfLongEdge = 0.78f,
        )

        rig.shoot()

        val page = rig.viewModel.uiState.value.session!!.pages.single()
        assertThat(rig.repository.page(page.id)!!.recipe.focalOfLongEdge).isEqualTo(0.78f)
    }

    @Test
    fun a_still_with_no_focal_length_leaves_the_recipe_without_one() = runTest {
        val rig = rig()

        rig.shoot()

        val page = rig.viewModel.uiState.value.session!!.pages.single()
        assertThat(rig.repository.page(page.id)!!.recipe.focalOfLongEdge).isNull()
    }

    @Test
    fun a_document_that_cannot_be_reopened_starts_no_draft_and_says_so() = runTest {
        // A1b-014: the pages must never be filed as a new document the person did not choose.
        val before = sharedStore.documents.allIdsIncludingTrashed().size
        val rig = rig(resume = DocumentId("not-there"))

        val state = rig.viewModel.uiState.value
        assertThat(state.resumeFailed).isTrue()
        assertThat(state.session).isNull()
        assertThat(sharedStore.documents.allIdsIncludingTrashed()).hasSize(before)
    }

    @Test
    fun an_unexpected_failure_while_finishing_frees_the_screen_and_says_the_save_failed() = runTest {
        // A1b-016: the app stays up, busy is cleared so Done and Close work again, and the message is the save one.
        val failing = object : ConfigOnlyCaptureMode(
            info = CaptureModeInfo(
                id = "document",
                titleKey = "capture_mode_document",
                defaultFilterId = "auto",
                defaultDocType = DocumentType.DOCUMENT,
                sourceMode = SourceMode.DOCUMENT,
            ),
        ) {
            override suspend fun onSessionFinished(context: CaptureContext) = error("a bug")
        }
        val rig = rig(registry = CaptureModeRegistry(listOf(failing)))
        rig.shoot()

        rig.viewModel.onAction(CameraAction.Finish)

        val state = rig.viewModel.uiState.value
        assertThat(state.busy).isFalse()
        assertThat(state.lastErrorKey).isEqualTo("save_failed")
        assertThat(state.finishedDocumentId).isNull()
    }

    @Test
    fun a_retaken_shot_leaves_nothing_behind() = runTest {
        val rig = rig(checkCrop = true)
        val documentId = rig.viewModel.uiState.value.session!!.documentId

        rig.viewModel.onAction(CameraAction.Shutter)
        rig.viewModel.onAction(CameraAction.RetakeShot)

        val state = rig.viewModel.uiState.value
        assertThat(state.cropCheck).isNull()
        assertThat(state.capturing).isFalse()
        assertThat(state.session!!.pages).isEmpty()
        assertThat(rig.repository.pages(documentId)).isEmpty()
    }

    @Test
    fun a_crop_the_person_settled_on_that_cannot_be_saved_is_said_and_the_shot_is_kept() = runTest {
        val rig = rig(checkCrop = true)

        rig.viewModel.onAction(CameraAction.Shutter)
        val check = rig.viewModel.uiState.value.cropCheck!!
        // The page is gone before the answer, so the corners the person chose have nowhere to be written.
        rig.repository.deletePage(check.pageId)
        val moved = Quad(Point(0.1f, 0.1f), Point(0.9f, 0.12f), Point(0.88f, 0.9f), Point(0.12f, 0.88f))
        rig.viewModel.onAction(CameraAction.KeepCrop(moved))

        val state = rig.viewModel.uiState.value
        assertThat(state.cropCheck).isNull()
        assertThat(state.lastErrorKey).isEqualTo("error_persist_page")
        assertThat(state.session!!.pages.map { it.id }).containsExactly(check.pageId)
    }

    @Test
    fun choosing_a_mode_before_the_first_page_makes_the_draft_that_kind_of_document() = runTest {
        val rig = rig(registry = CaptureModeRegistry(listOf(mode, receiptMode), defaultId = "document"))
        val documentId = rig.viewModel.uiState.value.session!!.documentId

        rig.viewModel.onAction(CameraAction.SelectMode("receipt"))

        assertThat(rig.viewModel.uiState.value.activeModeId).isEqualTo("receipt")
        val stored = rig.repository.document(documentId)!!
        assertThat(stored.sourceMode).isEqualTo(SourceMode.RECEIPT)
        assertThat(stored.docType).isEqualTo(DocumentType.RECEIPT)
    }

    @Test
    fun choosing_a_mode_after_a_page_keeps_what_the_document_already_is() = runTest {
        val rig = rig(registry = CaptureModeRegistry(listOf(mode, receiptMode), defaultId = "document"))
        val documentId = rig.viewModel.uiState.value.session!!.documentId
        rig.shoot()

        rig.viewModel.onAction(CameraAction.SelectMode("receipt"))

        assertThat(rig.viewModel.uiState.value.activeModeId).isEqualTo("receipt")
        assertThat(rig.repository.document(documentId)!!.sourceMode).isEqualTo(SourceMode.DOCUMENT)
    }

    @Test
    fun an_id_photo_finishes_on_the_shutter_and_names_its_picture_for_the_maker() = runTest {
        val idPhoto = object : ConfigOnlyCaptureMode(
            info = CaptureModeInfo(
                id = "idphoto",
                titleKey = "capture_mode_idphoto",
                defaultFilterId = "original",
                defaultDocType = DocumentType.PHOTO,
                sourceMode = SourceMode.PHOTO,
            ),
        ) {
            override val opensIdPhotoMaker: Boolean get() = true
        }
        val rig = rig(registry = CaptureModeRegistry(listOf(mode, idPhoto), defaultId = "document"))
        rig.viewModel.onAction(CameraAction.SelectMode("idphoto"))

        rig.shoot()

        val state = rig.viewModel.uiState.value
        val finished = state.finishedDocumentId!!
        assertThat(state.finishedIdPhotoPageId).isEqualTo(rig.repository.pages(finished).single().id)
    }

    @Test
    fun a_spread_copied_then_put_in_order_keeps_both_halves_in_the_tray() = runTest {
        // What the book modes do with each shot: copy the page for the second half, then put the pages in order.
        val splitting = object : ConfigOnlyCaptureMode(
            info = CaptureModeInfo(
                id = "book",
                titleKey = "capture_mode_book",
                defaultFilterId = "auto",
                defaultDocType = DocumentType.BOOK,
                sourceMode = SourceMode.BOOK,
            ),
        ) {
            override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
                val spread = context.lastPageId()
                val copy = context.duplicatePage(spread) ?: return true
                context.reorderPages(context.pageIds().filter { it != copy } + copy)
                return true
            }
        }
        val rig = rig(registry = CaptureModeRegistry(listOf(splitting), defaultId = "book"))

        rig.shoot()
        rig.shoot()

        val session = rig.viewModel.uiState.value.session!!
        assertThat(session.pages).hasSize(4)
        assertThat(rig.viewModel.uiState.value.addedCount).isEqualTo(4)
        assertThat(rig.repository.pages(session.documentId).map { it.id }).isEqualTo(session.pages.map { it.id })
    }

    @Test
    fun the_book_start_page_names_the_next_spread_whatever_was_taken_before() = runTest {
        val rig = rig()
        rig.shoot()
        rig.shoot()

        rig.viewModel.onAction(CameraAction.EditBookStart(true))
        assertThat(rig.viewModel.uiState.value.editingBookStart).isTrue()
        rig.viewModel.onAction(CameraAction.SetBookStart(34))

        val state = rig.viewModel.uiState.value
        assertThat(state.editingBookStart).isFalse()
        assertThat(BookCounter.nextSpread(state.bookStartPage, state.addedCount)).isEqualTo(34 to 35)
    }

    @Test
    fun long_pieces_that_could_not_be_joined_are_kept_and_said_so() = runTest {
        val joining = object : ConfigOnlyCaptureMode(
            info = CaptureModeInfo(
                id = "long",
                titleKey = "capture_mode_long",
                defaultFilterId = "receipt",
                defaultDocType = DocumentType.RECEIPT,
                sourceMode = SourceMode.LONG,
            ),
        ) {
            override val joinsPieces: Boolean get() = true

            override suspend fun onSessionFinished(context: CaptureContext) {
                context.stitch(context.capturedThisSession())
            }
        }
        val unreadable = object : app.openscanner.engine.imaging.PixelCodec {
            override fun decode(jpeg: ByteArray): app.openscanner.engine.imaging.PixelImage? = null

            override fun encode(image: app.openscanner.engine.imaging.PixelImage, quality: Int): ByteArray? = null
        }
        val rig = rig(
            registry = CaptureModeRegistry(listOf(joining), defaultId = "long"),
            pageMoves = {
                app.openscanner.core.domain.document.PageMoves(it, codec = unreadable, dispatchers = TestDispatchers(eager = true))
            },
        )
        assertThat(rig.viewModel.uiState.value.joinsPieces).isTrue()
        rig.shoot()
        rig.shoot()

        rig.viewModel.onAction(CameraAction.Finish)

        assertThat(rig.viewModel.uiState.value.finishNotice!!.stitched).isFalse()
        assertThat(rig.repository.pages(rig.viewModel.uiState.value.finishedDocumentId!!)).hasSize(2)
    }

    @Test
    fun shots_that_could_not_be_combined_are_said_so_when_the_session_finishes() = runTest {
        val combining = object : ConfigOnlyCaptureMode(
            info = CaptureModeInfo(
                id = "photo",
                titleKey = "capture_mode_photo",
                defaultFilterId = "original",
                defaultDocType = DocumentType.PHOTO,
                sourceMode = SourceMode.PHOTO,
            ),
        ) {
            override suspend fun onSessionFinished(context: CaptureContext) {
                context.fuseGlare(context.capturedThisSession())
            }
        }
        // A codec that reads nothing: the shots cannot be decoded, so they cannot be combined.
        val unreadable = object : app.openscanner.engine.imaging.PixelCodec {
            override fun decode(jpeg: ByteArray): app.openscanner.engine.imaging.PixelImage? = null

            override fun encode(image: app.openscanner.engine.imaging.PixelImage, quality: Int): ByteArray? = null
        }
        val rig = rig(
            registry = CaptureModeRegistry(listOf(combining), defaultId = "photo"),
            pageMoves = {
                app.openscanner.core.domain.document.PageMoves(it, codec = unreadable, dispatchers = TestDispatchers(eager = true))
            },
        )
        rig.shoot()
        rig.shoot()

        rig.viewModel.onAction(CameraAction.Finish)

        assertThat(rig.viewModel.uiState.value.finishNotice!!.glareReduction).isEqualTo(GLARE_NOT_COMBINED)
        assertThat(rig.repository.pages(rig.viewModel.uiState.value.finishedDocumentId!!)).hasSize(2)
    }

    @Test
    fun a_mode_nobody_registered_is_ignored() = runTest {
        val rig = rig(registry = CaptureModeRegistry(listOf(mode, receiptMode), defaultId = "document"))

        rig.viewModel.onAction(CameraAction.SelectMode("hologram"))

        assertThat(rig.viewModel.uiState.value.activeModeId).isEqualTo("document")
    }

    @Test
    fun a_code_seen_in_two_frames_opens_the_sheet_and_goes_in_the_history() = runTest {
        val history = BarcodeHistory(
            sharedStore.barcodeScans,
            TestDispatchers(eager = true, scheduler = testScheduler),
            sealer = testSealedText(),
            now = {
                1_000L
            },
        )
        val rig = barcodeRig(history)
        inView = listOf(code("https://example.org"))

        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        assertThat(rig.viewModel.uiState.value.barcodeResult).isNull()
        now += 100
        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))

        val state = rig.viewModel.uiState.value
        assertThat(state.barcodeResult?.text).isEqualTo("https://example.org")
        assertThat(state.readsBarcodes).isTrue()
        // The sheet is shown before the history is written. The write can finish on another thread when the suite is busy, so it is
        // waited for in real time (bounded), not read the instant the frame returns.
        advanceUntilIdle()
        val written = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.withTimeoutOrNull(HISTORY_WAIT_MS) {
                while (history.count() == 0) kotlinx.coroutines.delay(10)
                history.count()
            }
        }
        assertThat(written).isEqualTo(1)
    }

    @Test
    fun a_second_code_waits_until_the_open_sheet_is_closed() = runTest {
        // A1-016: the sheet never changes under the person's finger.
        val rig = barcodeRig()
        inView = listOf(code("first"))
        repeat(2) {
            now += 100
            rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        }
        inView = listOf(code("second"))
        repeat(3) {
            now += 100
            rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        }
        assertThat(rig.viewModel.uiState.value.barcodeResult?.text).isEqualTo("first")

        rig.viewModel.onAction(CameraAction.DismissBarcode)

        assertThat(rig.viewModel.uiState.value.barcodeResult?.text).isEqualTo("second")
        rig.viewModel.onAction(CameraAction.DismissBarcode)
        assertThat(rig.viewModel.uiState.value.barcodeResult).isNull()
    }

    @Test
    fun document_mode_offers_a_code_it_sees_and_opens_it_in_the_sheet() = runTest {
        // G-003: no switch to the barcode mode, and the shutter is never stopped.
        val rig = rig(barcodes = reader)
        inView = listOf(code("https://example.org"))

        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))

        assertThat(rig.viewModel.uiState.value.noticedCode?.text).isEqualTo("https://example.org")
        rig.viewModel.onAction(CameraAction.OpenNoticedCode)
        assertThat(rig.viewModel.uiState.value.barcodeResult?.text).isEqualTo("https://example.org")
        assertThat(rig.viewModel.uiState.value.noticedCode).isNull()
    }

    @Test
    fun a_hidden_code_is_not_offered_again_until_it_has_left_the_picture() = runTest {
        val rig = rig(barcodes = reader)
        inView = listOf(code("https://example.org"))
        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        rig.viewModel.onAction(CameraAction.HideNoticedCode)

        now += 600
        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        assertThat(rig.viewModel.uiState.value.noticedCode).isNull()

        inView = emptyList()
        repeat(3) {
            now += 600
            rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        }
        inView = listOf(code("https://example.org"))
        now += 600
        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        assertThat(rig.viewModel.uiState.value.noticedCode?.text).isEqualTo("https://example.org")
    }

    @Test
    fun the_first_code_in_view_is_outlined() = runTest {
        val rig = barcodeRig()
        inView = listOf(code("x"))

        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))

        val quad = rig.viewModel.liveState.value.detectedQuad
        assertThat(quad?.topLeft?.x).isEqualTo(0.3f)
        assertThat(quad?.bottomRight?.y).isEqualTo(0.7f)
    }

    @Test
    fun a_dismissed_code_is_not_offered_again_while_it_stays_in_view() = runTest {
        val rig = barcodeRig()
        inView = listOf(code("same"))
        repeat(2) {
            now += 100
            rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        }
        rig.viewModel.onAction(CameraAction.DismissBarcode)
        assertThat(rig.viewModel.uiState.value.barcodeResult).isNull()

        repeat(5) {
            now += 100
            rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        }

        assertThat(rig.viewModel.uiState.value.barcodeResult).isNull()
    }

    @Test
    fun the_barcode_mode_takes_no_pages_and_runs_no_page_guidance() = runTest {
        val rig = barcodeRig()
        inView = emptyList()

        rig.viewModel.onAnalysisFrame(sharpFrame(rig.viewModel))

        val state = rig.viewModel.uiState.value
        val live = rig.viewModel.liveState.value
        assertThat(state.pageCount).isEqualTo(0)
        assertThat(live.guidance.readyToCapture).isFalse()
        assertThat(live.detectedQuad).isNull()
    }

    @Test
    fun a_shutter_press_in_the_barcode_mode_takes_no_page() = runTest {
        // The volume keys and TalkBack reach the shutter in every mode; a barcode mode has no page to take.
        val rig = barcodeRig()
        rig.facade.stillToReturn = CapturedStill(
            jpeg = byteArrayOf(1), width = 4000, height = 3000, rotationDegrees = 0,
            cropLeft = 0, cropTop = 0, cropRight = 4000, cropBottom = 3000,
        )

        rig.shoot()

        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(0)
    }

    @Test
    fun switching_away_from_the_barcode_mode_closes_the_sheet() = runTest {
        val rig = barcodeRig()
        inView = listOf(code("x"))
        repeat(2) {
            now += 100
            rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        }
        assertThat(rig.viewModel.uiState.value.barcodeResult).isNotNull()

        rig.viewModel.onAction(CameraAction.SelectMode("document"))

        assertThat(rig.viewModel.uiState.value.barcodeResult).isNull()
        assertThat(rig.viewModel.uiState.value.readsBarcodes).isFalse()
    }

    @Test
    fun a_reader_that_cannot_start_is_reported_not_ignored() = runTest {
        val rig = rig(
            registry = CaptureModeRegistry(listOf(mode, barcodeMode), defaultId = "document"),
            barcodes = object : BarcodeDecoder {
                override suspend fun isAvailable() = false

                override suspend fun decode(luma: ByteArray, width: Int, height: Int) = emptyList<BarcodeValue>()
            },
        )
        rig.viewModel.onAction(CameraAction.SelectMode("barcode"))

        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))

        assertThat(rig.viewModel.uiState.value.barcodeUnavailable).isTrue()
    }

    @Test
    fun text_grab_outlines_the_lines_in_the_viewfinder_and_a_tapped_one_is_offered() = runTest {
        var reads = 0
        val line = app.openscanner.feature.camera.contract.LiveTextLine("Platform 9", 0.1f, 0.4f, 0.6f, 0.45f)
        val grabber = object : TextGrabber {
            override suspend fun read(jpeg: ByteArray): TextGrabOutcome = TextGrabOutcome.Lines(emptyList())

            override suspend fun readFrame(luminance: ByteArray, width: Int, height: Int) =
                listOf(line).also { reads++ }
        }
        val rig = textGrabRig(grabber)

        // Ten frames a tenth of a second apart: read once, then not again until a second and a half has gone by.
        rig.feed(variant = 0, frames = 10)
        assertThat(reads).isEqualTo(1)
        assertThat(rig.viewModel.uiState.value.liveText).containsExactly(line)
        rig.feed(variant = 0, frames = 6)
        assertThat(reads).isEqualTo(2)

        rig.viewModel.onAction(CameraAction.PickLiveLine(line))
        assertThat(rig.viewModel.uiState.value.textGrab).isEqualTo(TextGrabState.Lines(listOf("Platform 9")))

        // Another mode shows none of it.
        rig.viewModel.onAction(CameraAction.SelectMode("document"))
        assertThat(rig.viewModel.uiState.value.liveText).isEmpty()
        assertThat(rig.viewModel.uiState.value.readsTextLive).isFalse()
    }

    private fun textGrabRig(grabber: TextGrabber?): Rig {
        val rig = rig(
            registry = CaptureModeRegistry(listOf(mode, textGrabMode), defaultId = "document"),
            textGrabber = grabber,
        )
        rig.viewModel.onAction(CameraAction.SelectMode("textgrab"))
        return rig
    }

    private fun Rig.shoot() = viewModel.onAction(CameraAction.Shutter)

    /** A clock the test moves by hand. */
    private var now = 0L

    /** A frame with a page of text lines on a dark desk: sharp, well exposed, and identical every time. */
    private fun sharpFrame(viewModel: CameraViewModel): LumaImage {
        val w = 160
        val h = 120
        val plane = ByteArray(w * h) { index ->
            val x = index % w
            val y = index / w
            val onPage = x in 16..144 && y in 12..108
            when {
                !onPage -> 70
                y % 4 == 0 -> 30
                else -> 200
            }.toByte()
        }
        return app.openscanner.engine.imaging.LumaFrames.copyUpright(
            plane = java.nio.ByteBuffer.wrap(plane), width = w, height = h, rowStride = w, pixelStride = 1,
            crop = app.openscanner.engine.imaging.CropRect(0, 0, w, h), rotationDegrees = 0,
            out = viewModel.framePool.acquire()!!,
        )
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
    fun a_camera_that_restarts_drops_the_outline_it_had() = runTest {
        val rig = rig()
        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        assertThat(rig.viewModel.liveState.value.detectedQuad).isEqualTo(page)
        // A restart can turn the picture, so the outline of the old picture must not stay on the screen or reach the shutter.
        rig.viewModel.onCameraState(CameraState.Starting)
        assertThat(rig.viewModel.liveState.value.detectedQuad).isNull()
    }

    @Test
    fun a_detected_page_becomes_the_outline() = runTest {
        val rig = rig()
        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        assertThat(rig.viewModel.liveState.value.detectedQuad).isEqualTo(page)
    }

    @Test
    fun the_outline_clears_after_the_page_stays_missing() = runTest {
        val rig = rig()
        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))
        detector.answer = Detection.fullFrame()
        repeat(6) { rig.viewModel.onAnalysisFrame(frame(rig.viewModel)) }
        assertThat(rig.viewModel.liveState.value.detectedQuad).isNull()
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

    @Test
    fun the_mode_is_told_about_a_capture_after_the_page_joined_the_session() = runTest {
        val rig = rig()
        rig.shoot()
        rig.shoot()
        // The count includes the page just taken, and the last page is that page: not the previous one.
        assertThat(seenByMode.map { it.first }).containsExactly(1, 2).inOrder()
        val pages = rig.viewModel.uiState.value.session!!.pages
        assertThat(seenByMode.last().second).isEqualTo(pages.last().id)
    }

    @Test
    fun finishing_promotes_the_draft_and_tells_the_screen_to_leave() = runTest {
        val rig = rig()
        rig.shoot()
        assertThat(rig.repository.latestDraft()).isNotNull()
        rig.viewModel.onAction(CameraAction.Finish)
        assertThat(rig.repository.latestDraft()).isNull()
        assertThat(rig.viewModel.uiState.value.finishedDocumentId).isNotNull()
    }

    @Test
    fun a_reopened_draft_keeps_its_pages_and_carries_on() = runTest {
        val first = rig()
        first.shoot()
        first.shoot()
        val documentId = first.viewModel.uiState.value.session!!.documentId

        val again = rig(resume = documentId)
        assertThat(again.viewModel.uiState.value.session!!.pages).hasSize(2)
        assertThat(again.viewModel.uiState.value.addedCount).isEqualTo(0)
        again.shoot()
        assertThat(again.viewModel.uiState.value.session!!.pages).hasSize(3)
        assertThat(again.viewModel.uiState.value.addedCount).isEqualTo(1)
        assertThat(again.repository.pages(documentId)).hasSize(3)
    }

    /** Pages in Trash, as the document feature's handler puts them back. */
    private fun pagesIn(repository: DocumentRepository): TrashKindHandler = object : TrashKindHandler {
        private val pages = PageTrash(repository)
        override val kind: String = TrashKinds.PAGE
        override val labelRes: Int = 0

        override suspend fun putBack(item: TrashItem): Boolean = pages.putBack(item)

        override suspend fun deleteForever(item: TrashItem) = pages.deleteForever(item)
    }

    @Test
    fun discard_sends_a_new_scan_to_trash_whole_and_tells_the_screen_to_close() = runTest {
        val rig = rig(withTrash = true)
        rig.shoot()
        rig.shoot()
        val documentId = rig.viewModel.uiState.value.session!!.documentId

        rig.viewModel.onAction(CameraAction.Discard)

        val discarded = rig.viewModel.uiState.value.discarded!!
        assertThat(discarded.pages).isEqualTo(2)
        assertThat(discarded.documentId).isEqualTo(documentId)
        // In Trash with its pages and files, not purged: Undo, or Put back for 30 days, makes it the unfinished scan again.
        assertThat(rig.repository.document(documentId)!!.isTrashed).isTrue()
        assertThat(rig.repository.pages(documentId)).hasSize(2)
        assertThat(rig.repository.latestDraft()).isNull()
        // No new session was started: the camera closes.
        assertThat(rig.viewModel.uiState.value.session).isNull()
    }

    @Test
    fun a_page_deleted_from_the_tray_goes_to_trash_and_its_undo_puts_it_back_in_place() = runTest {
        val rig = rig(withTrash = true)
        rig.shoot()
        rig.shoot()
        rig.shoot()
        val documentId = rig.viewModel.uiState.value.session!!.documentId
        val before = rig.viewModel.uiState.value.session!!.pages.map { it.id }

        rig.viewModel.onAction(CameraAction.DeletePage(before[1]))

        val trashed = rig.viewModel.uiState.value.trashedPage!!
        assertThat(rig.viewModel.uiState.value.session!!.pages.map { it.id }).containsExactly(before[0], before[2]).inOrder()
        assertThat(rig.repository.pages(documentId).map { it.id }).containsExactly(before[0], before[2]).inOrder()
        assertThat(trashItems.snapshot.single { it.id == trashed.itemId.value }.kind).isEqualTo(TrashKinds.PAGE)

        // What the screen's Undo does: the page comes back from Trash, then into the tray where it was.
        val trash = trashOver(rig.repository, items = trashItems, handlers = setOf(pagesIn(rig.repository)))
        assertThat(trash.putBack(trashed.itemId)).isTrue()
        rig.viewModel.onAction(CameraAction.PageBack(trashed.itemId))

        assertThat(rig.repository.pages(documentId).map { it.id }).containsExactly(*before.toTypedArray()).inOrder()
        assertThat(rig.viewModel.uiState.value.session!!.pages.map { it.id }).containsExactly(*before.toTypedArray()).inOrder()
    }

    @Test
    fun discarding_while_adding_pages_removes_only_the_added_ones() = runTest {
        val first = rig()
        first.shoot()
        first.shoot()
        val documentId = first.viewModel.uiState.value.session!!.documentId
        first.viewModel.onAction(CameraAction.Finish)

        val again = rig(resume = documentId)
        again.shoot()
        again.viewModel.onAction(CameraAction.Discard)

        assertThat(again.repository.pages(documentId)).hasSize(2)
        assertThat(again.repository.document(documentId)).isNotNull()
        assertThat(again.viewModel.uiState.value.session!!.pages).hasSize(2)
    }

    @Test
    fun discarding_pages_added_to_a_document_sends_each_to_trash_and_keeps_the_document() = runTest {
        val first = rig()
        first.shoot()
        val documentId = first.viewModel.uiState.value.session!!.documentId
        first.viewModel.onAction(CameraAction.Finish)

        val again = rig(resume = documentId, withTrash = true)
        again.shoot()
        again.shoot()
        again.viewModel.onAction(CameraAction.Discard)

        val discarded = again.viewModel.uiState.value.discarded!!
        assertThat(discarded.documentId).isNull()
        assertThat(discarded.itemIds).hasSize(2)
        assertThat(again.repository.pages(documentId)).hasSize(1)
        assertThat(again.repository.document(documentId)!!.isTrashed).isFalse()
    }

    @Test
    fun a_retake_puts_the_new_page_where_the_old_one_was() = runTest {
        val first = rig()
        first.shoot()
        first.shoot()
        val documentId = first.viewModel.uiState.value.session!!.documentId
        val before = first.repository.pages(documentId).map { it.id }

        val retake = rig(resume = documentId, retake = before[0])
        retake.shoot()

        val after = retake.repository.pages(documentId).map { it.id }
        assertThat(after).hasSize(2)
        assertThat(after[1]).isEqualTo(before[1])
        assertThat(after[0]).isNotEqualTo(before[0])
        assertThat(retake.viewModel.uiState.value.finishedDocumentId).isEqualTo(documentId)
    }

    @Test
    fun auto_capture_waits_out_the_whole_window_before_it_fires() = runTest {
        val rig = rig()
        // The same locked, steady page every frame, 100 ms apart.
        suspend fun frameAt(time: Long) {
            now = time
            rig.viewModel.onAnalysisFrame(sharpFrame(rig.viewModel))
        }
        var t = 0L
        while (!rig.viewModel.liveState.value.guidance.readyToCapture) {
            frameAt(t)
            t += 100
            assertThat(t).isLessThan(5_000L)
        }
        val readyAt = t - 100
        while (t <= readyAt + 1_400) {
            frameAt(t)
            t += 100
        }
        assertThat(rig.viewModel.liveState.value.guidance.readyToCapture).isTrue()
        // Ready for less than the 1.5 s window (A1-011): nothing has been captured.
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(0)

        while (t <= readyAt + 1_900) {
            frameAt(t)
            t += 100
        }
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(1)
    }

    @Test
    fun a_page_left_under_the_phone_is_captured_once() = runTest {
        val rig = rig()
        for (t in 0..12000 step 100) {
            now = t.toLong()
            rig.viewModel.onAnalysisFrame(sharpFrame(rig.viewModel))
        }
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(1)
    }

    @Test
    fun a_sheet_over_the_viewfinder_holds_auto_capture_until_it_is_gone() = runTest {
        val rig = rig()
        rig.viewModel.setSheetOver(true)
        for (t in 0..8000 step 100) {
            now = t.toLong()
            rig.viewModel.onAnalysisFrame(sharpFrame(rig.viewModel))
        }
        // The page was ready for the whole window, but a sheet (settings, the close question) was over it: nothing is taken behind it.
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(0)

        rig.viewModel.setSheetOver(false)
        for (t in 8100..9000 step 100) {
            now = t.toLong()
            rig.viewModel.onAnalysisFrame(sharpFrame(rig.viewModel))
        }
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(1)
    }

    @Test
    fun finish_and_discard_wait_while_a_shot_is_on_its_crop() = runTest {
        val rig = rig(checkCrop = true)
        rig.viewModel.onAction(CameraAction.Shutter)
        val check = rig.viewModel.uiState.value.cropCheck!!

        rig.viewModel.onAction(CameraAction.Finish)
        rig.viewModel.onAction(CameraAction.Discard)

        // The shot is not a page until the person keeps it, so neither Save nor Discard may act on it yet.
        assertThat(rig.viewModel.uiState.value.finishedDocumentId).isNull()
        assertThat(rig.viewModel.uiState.value.discarded).isNull()
        assertThat(rig.viewModel.uiState.value.cropCheck).isEqualTo(check)

        rig.viewModel.onAction(CameraAction.KeepCrop(check.quad))
        assertThat(rig.viewModel.uiState.value.session!!.pages.map { it.id }).containsExactly(check.pageId)
        rig.viewModel.onAction(CameraAction.Finish)
        assertThat(rig.viewModel.uiState.value.finishedDocumentId).isNotNull()
    }

    @Test
    fun turning_auto_capture_off_stops_it_firing_at_all() = runTest {
        val rig = rig()
        rig.viewModel.onAction(CameraAction.ToggleAutoCapture)
        for (t in 0..8000 step 100) {
            now = t.toLong()
            rig.viewModel.onAnalysisFrame(sharpFrame(rig.viewModel))
        }
        assertThat(rig.viewModel.uiState.value.autoCapture).isFalse()
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(0)
    }

    @Test
    fun a_tap_focuses_where_it_landed_and_a_long_press_locks_it() = runTest {
        val rig = rig()
        rig.viewModel.onAction(CameraAction.FocusAt(0.25f, 0.75f, lock = false))
        assertThat(rig.facade.lastFocus).isEqualTo(Triple(0.25f, 0.75f, false))
        assertThat(rig.viewModel.uiState.value.focusPoint!!.locked).isFalse()

        rig.viewModel.onAction(CameraAction.FocusAt(0.5f, 0.5f, lock = true))
        assertThat(rig.facade.lastFocus).isEqualTo(Triple(0.5f, 0.5f, true))
        assertThat(rig.viewModel.uiState.value.focusPoint!!.locked).isTrue()
    }

    @Test
    fun the_lens_control_cycles_through_the_lenses_and_asks_for_a_restart() = runTest {
        val rig = rig()
        rig.viewModel.onLenses(
            listOf(LensOption("2", 13f, true), LensOption("0", 24f, true), LensOption("3", 70f, false)),
            activeLensId = "0",
        )
        rig.viewModel.onAction(CameraAction.NextLens)
        assertThat(rig.facade.selectedLens).isEqualTo("3")
        assertThat(rig.viewModel.uiState.value.activeLensId).isEqualTo("3")
        rig.viewModel.onAction(CameraAction.NextLens)
        assertThat(rig.facade.selectedLens).isEqualTo("2")
    }

    @Test
    fun a_press_of_the_shutter_may_refocus_first() = runTest {
        val rig = rig()

        rig.shoot()

        assertThat(rig.facade.lastRefocus).isTrue()
    }

    @Test
    fun the_restart_follows_the_lens_asked_for_not_the_one_a_start_reports() = runTest {
        val rig = rig()

        rig.viewModel.onLenses(listOf(LensOption("0", 24f, true), LensOption("2", 13f, true)), activeLensId = "0")

        assertThat(rig.viewModel.uiState.value.requestedLensId).isNull()
        rig.viewModel.onAction(CameraAction.NextLens)
        assertThat(rig.viewModel.uiState.value.requestedLensId).isEqualTo("2")
    }

    @Test
    fun a_single_lens_has_nothing_to_switch_to() = runTest {
        val rig = rig()
        rig.viewModel.onLenses(listOf(LensOption("0", 24f, true)), activeLensId = "0")
        rig.viewModel.onAction(CameraAction.NextLens)
        assertThat(rig.facade.selectedLens).isNull()
    }

    /** Feeds the same sharp, steady page every 100 ms from [start] until the page is locked; returns the time it locked. */
    private fun lockOn(rig: Rig, start: Long): Long {
        var t = start
        while (!rig.viewModel.liveState.value.guidance.readyToCapture) {
            now = t
            rig.viewModel.onAnalysisFrame(sharpFrame(rig.viewModel))
            t += 100
            assertThat(t).isLessThan(start + 5_000L)
        }
        return t - 100
    }

    /** Feeds the same sharp, steady page every 100 ms from [from] to [until], both ends included. */
    private fun feedUntil(rig: Rig, from: Long, until: Long) {
        var t = from
        while (t <= until) {
            now = t
            rig.viewModel.onAnalysisFrame(sharpFrame(rig.viewModel))
            t += 100
        }
    }

    @Test
    fun the_page_focus_is_asked_when_the_page_locks_and_the_shot_waits_for_it() = runTest {
        val rig = rig()
        val hold = CompletableDeferred<Boolean>()
        rig.facade.pageFocusHold = hold

        val readyAt = lockOn(rig, 0L)

        assertThat(rig.facade.pageFocuses).hasSize(1)
        // Past the window, but not past the focus's cap from when the shot came due: the focus has not reported back, so no shot.
        feedUntil(rig, readyAt + 100, readyAt + 2_500)
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(0)
        hold.complete(true)
        feedUntil(rig, readyAt + 2_600, readyAt + 2_600)
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(1)
    }

    @Test
    fun a_focus_that_never_reports_back_lets_the_shot_go_once_its_cap_has_run() = runTest {
        val rig = rig()
        rig.facade.pageFocusHold = CompletableDeferred()

        val readyAt = lockOn(rig, 0L)
        // The shot comes due at the window's end (readyAt + 1500) and may be taken 1200 ms later.
        feedUntil(rig, readyAt + 100, readyAt + 2_600)
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(0)
        feedUntil(rig, readyAt + 2_700, readyAt + 2_700)
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(1)
    }

    @Test
    fun the_page_is_focused_once_per_lock_and_again_after_the_page_is_lost() = runTest {
        val rig = rig()

        val readyAt = lockOn(rig, 0L)
        feedUntil(rig, readyAt + 100, readyAt + 600)
        assertThat(rig.facade.pageFocuses).hasSize(1)

        // The page leaves the picture for a few frames: the lock is lost.
        detector.answer = Detection(page, 0f, DetectionSource.ML)
        feedUntil(rig, readyAt + 700, readyAt + 1_000)
        detector.answer = Detection(page, 0.9f, DetectionSource.ML)
        lockOn(rig, readyAt + 1_100)

        assertThat(rig.facade.pageFocuses).hasSize(2)
    }

    @Test
    fun a_tap_by_hand_takes_the_focus_and_the_shot_does_not_wait_for_the_camera() = runTest {
        val rig = rig()
        rig.facade.pageFocusHold = CompletableDeferred()

        val readyAt = lockOn(rig, 0L)
        rig.viewModel.onAction(CameraAction.FocusAt(0.25f, 0.75f, lock = false))
        feedUntil(rig, readyAt + 100, readyAt + 1_600)

        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(1)
        assertThat(rig.facade.pageFocuses).hasSize(1)
    }

    @Test
    fun the_shutter_refocuses_on_the_page_it_outlines_not_the_middle_of_the_picture() = runTest {
        val rig = rig()
        detector.answer = Detection(
            Quad(Point(0.1f, 0.1f), Point(0.5f, 0.1f), Point(0.5f, 0.5f), Point(0.1f, 0.5f)),
            0.9f,
            DetectionSource.ML,
        )
        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))

        rig.shoot()

        val at = rig.facade.lastRefocusAt!!
        assertThat(at.x).isWithin(1e-4f).of(0.3f)
        assertThat(at.y).isWithin(1e-4f).of(0.3f)
    }

    @Test
    fun a_lite_phone_looks_at_a_frame_only_when_the_interval_has_passed() = runTest {
        val rig = rig(analysisIntervalMillis = 150)
        val before = detector.looked

        // Frames offered 100 ms apart: the first is looked at, the next (100 ms on) is not, the one after (200 ms on) is.
        repeat(5) {
            rig.viewModel.onAnalysisFrame(variantFrame(rig.viewModel, 0))
            now += 100
        }

        assertThat(detector.looked - before).isEqualTo(3)
    }

    @Test
    fun with_no_interval_every_frame_offered_is_looked_at() = runTest {
        val rig = rig()
        val before = detector.looked

        repeat(5) {
            rig.viewModel.onAnalysisFrame(variantFrame(rig.viewModel, 0))
            now += 10
        }

        assertThat(detector.looked - before).isEqualTo(5)
    }

    @Test
    fun evidence_mode_asks_the_host_to_note_the_document_and_gets_the_stamp_text_back() = runTest {
        val asked = mutableListOf<Pair<DocumentId, Boolean>>()
        val host = object : app.openscanner.feature.camera.contract.EvidenceCapture {
            override fun canLocate() = false

            override suspend fun begin(documentId: DocumentId, stamp: Boolean): String? {
                asked += documentId to stamp
                return "2026-10-09 09:41:07 UTC"
            }
        }
        val rig =
            rig(registry = CaptureModeRegistry(listOf(mode, evidenceMode), defaultId = "document"), evidence = host)
        rig.viewModel.onAction(CameraAction.SelectMode("evidence"))

        rig.shoot()

        val documentId = rig.viewModel.uiState.value.session!!.documentId
        assertThat(asked).containsExactly(documentId to false)
        assertThat(evidenceMode.stamps).containsExactly("2026-10-09 09:41:07 UTC")
    }

    @Test
    fun a_build_with_no_evidence_support_gets_no_stamp_and_still_takes_the_page() = runTest {
        val rig = rig(registry = CaptureModeRegistry(listOf(mode, evidenceMode), defaultId = "document"))
        rig.viewModel.onAction(CameraAction.SelectMode("evidence"))

        rig.shoot()

        assertThat(evidenceMode.stamps).containsExactly(null)
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(1)
    }

    @Test
    fun text_grab_reads_the_still_and_shows_its_lines_without_making_a_page() = runTest {
        var seen: ByteArray? = null
        val rig = textGrabRig { jpeg ->
            seen = jpeg
            TextGrabOutcome.Lines(listOf("Exit", "Platform 4"))
        }

        rig.shoot()

        assertThat(seen).isEqualTo(byteArrayOf(1, 2, 3))
        assertThat(rig.viewModel.uiState.value.textGrab).isEqualTo(TextGrabState.Lines(listOf("Exit", "Platform 4")))
        // Nothing was kept: no page in the session, none in the store, and the mode never heard of a capture.
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(0)
        assertThat(rig.viewModel.uiState.value.capturing).isFalse()
        val documentId = rig.viewModel.uiState.value.session!!.documentId
        assertThat(rig.repository.pages(documentId)).isEmpty()
        assertThat(seenByMode).isEmpty()
    }

    @Test
    fun text_grab_without_a_recogniser_says_so() = runTest {
        val rig = textGrabRig(grabber = null)

        rig.shoot()

        assertThat(rig.viewModel.uiState.value.textGrab).isEqualTo(TextGrabState.Unavailable)
    }

    @Test
    fun a_picture_that_could_not_be_read_is_a_failure_not_an_empty_result() = runTest {
        val rig = textGrabRig { TextGrabOutcome.Failed("textgrab_unreadable") }

        rig.shoot()

        assertThat(rig.viewModel.uiState.value.textGrab).isEqualTo(TextGrabState.Failed("textgrab_unreadable"))
    }

    @Test
    fun closing_the_text_sheet_or_changing_mode_clears_it() = runTest {
        val rig = textGrabRig { TextGrabOutcome.Lines(listOf("x")) }
        rig.shoot()

        rig.viewModel.onAction(CameraAction.DismissTextGrab)
        assertThat(rig.viewModel.uiState.value.textGrab).isEqualTo(TextGrabState.None)

        rig.shoot()
        rig.viewModel.onAction(CameraAction.SelectMode("document"))
        assertThat(rig.viewModel.uiState.value.textGrab).isEqualTo(TextGrabState.None)
    }

    @Test
    fun a_document_mode_shutter_still_makes_a_page_when_a_grabber_is_present() = runTest {
        val rig = rig(textGrabber = { TextGrabOutcome.Lines(listOf("never asked")) })

        rig.shoot()

        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(1)
        assertThat(rig.viewModel.uiState.value.textGrab).isEqualTo(TextGrabState.None)
    }

    // ---- stacks (M1 1.16) -------------------------------------------------------------------------------------------

    /** The camera's view of a page: a block of dark in a place that depends on [variant], so fingerprints differ. */
    private fun variantFrame(viewModel: CameraViewModel, variant: Int): LumaImage {
        val w = 160
        val h = 120
        val plane = ByteArray(w * h) { index ->
            val x = index % w
            val y = index / w
            val onPage = x in 16..144 && y in 12..108
            val block = when (variant) {
                0 -> {
                    false
                }

                1 -> {
                    x in 20..70 && y in 16..60
                }

                2 -> {
                    x in 90..140 && y in 60..104
                }

                else -> {
                    // Any other page: a block in one of nine cells of the page, in an order that never puts two pages
                    // within five of each other in the same cell, so no page looks like one just taken.
                    val cell = intArrayOf(0, 4, 8, 2, 6, 1, 5, 3, 7)[variant % 9]
                    val left = 18 + (cell % 3) * 42 + 2
                    val top = 14 + (cell / 3) * 32 + 2
                    x in left..(left + 34) && y in top..(top + 26)
                }
            }
            when {
                !onPage -> 70
                block -> 10
                y % 4 == 0 -> 30
                else -> 200
            }.toByte()
        }
        return app.openscanner.engine.imaging.LumaFrames.copyUpright(
            plane = java.nio.ByteBuffer.wrap(plane), width = w, height = h, rowStride = w, pixelStride = 1,
            crop = app.openscanner.engine.imaging.CropRect(0, 0, w, h), rotationDegrees = 0,
            out = viewModel.framePool.acquire()!!,
        )
    }

    private fun Rig.feed(variant: Int, frames: Int) {
        repeat(frames) {
            now += 100
            viewModel.onAnalysisFrame(variantFrame(viewModel, variant))
        }
    }

    private fun Rig.pageAway() {
        detector.answer = Detection(page, 0f, DetectionSource.ML)
        repeat(6) {
            now += 100
            viewModel.onAnalysisFrame(frame(viewModel))
        }
        detector.answer = Detection(page, 0.9f, DetectionSource.ML)
    }

    @Test
    fun continuous_mode_takes_a_steady_page_without_the_dwell_and_skips_a_page_it_has_just_taken() = runTest {
        val rig = rig()
        rig.viewModel.onAction(CameraAction.ToggleContinuous)
        assertThat(rig.viewModel.uiState.value.continuous).isTrue()

        // A steady page is taken at once, inside the 1.5 s auto-capture window: continuous mode has no dwell.
        rig.feed(variant = 0, frames = 14)
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(1)
        // On the frame it judged sharpest, with no refocus first to move the moment.
        assertThat(rig.facade.lastRefocus).isFalse()

        // The same page put back is not taken again, and the prompt says why.
        rig.pageAway()
        rig.feed(variant = 0, frames = 20)
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(1)
        assertThat(rig.viewModel.uiState.value.promptKey).isEqualTo("duplicate_skipped")

        // A different page is.
        rig.pageAway()
        rig.feed(variant = 1, frames = 14)
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(2)
        assertThat(rig.viewModel.uiState.value.duplicateSkipped).isFalse()
    }

    @Test
    fun without_continuous_mode_a_steady_page_still_waits_the_whole_window() = runTest {
        val rig = rig()

        rig.feed(variant = 0, frames = 14)

        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(0)
    }

    private val ink: LumaImage = run {
        val w = 600
        val h = 840
        LumaImage(w, h, ByteArray(w * h) { i -> if ((i / w) % 20 < 3 && i % w in 60..540) 20 else -1 })
    }
    private val blank = LumaImage(600, 840, ByteArray(600 * 840) { -1 })
    private val separator = LumaImage(600, 840, SeparatorSheet.render(600, 840))

    /** The pictures a test files under each page's path; the camera is told to decode these instead of files. */
    private class Pictures(val byPath: MutableMap<String, LumaImage> = mutableMapOf())

    private fun picturesRig(
        pictures: Pictures,
        barcodes: BarcodeDecoder? = null,
        oneDocument: Boolean = false,
        withTrash: Boolean = false,
    ): Rig = rig(
        barcodes = barcodes,
        loadLuma = { path, _ -> pictures.byPath[path] },
        oneDocument = oneDocument,
        withTrash = withTrash,
    )

    private fun Rig.shootPicture(pictures: Pictures, picture: LumaImage): PageId {
        shoot()
        val taken = viewModel.uiState.value.session!!.pages.last()
        pictures.byPath[taken.originalPath] = picture
        return taken.id
    }

    @Test
    fun a_stack_with_separator_sheets_finishes_as_one_document_per_run_of_pages() = runTest {
        val pictures = Pictures()
        val rig = picturesRig(pictures)
        val draft = rig.viewModel.uiState.value.session!!.documentId
        val a1 = rig.shootPicture(pictures, ink)
        val a2 = rig.shootPicture(pictures, ink)
        rig.shootPicture(pictures, separator)
        val b1 = rig.shootPicture(pictures, ink)
        rig.shootPicture(pictures, separator)
        val c1 = rig.shootPicture(pictures, ink)

        rig.viewModel.onAction(CameraAction.Finish)

        val state = rig.viewModel.uiState.value
        val first = state.finishedDocumentId!!
        assertThat(state.finishNotice!!.documents).isEqualTo(3)
        assertThat(rig.repository.pages(first).map { it.id }).containsExactly(a1, a2).inOrder()
        // The first part comes first; the later parts are created in the same instant, so their part titles order them.
        val all = rig.repository.observeLive().first().sortedWith(compareBy({ it.id != first }, { it.createdAt }, { it.title }))
        assertThat(all.map { it.pageCount }).containsExactly(2, 1, 1)
        val later = all.drop(1).map { doc -> rig.repository.pages(doc.id).single().id }
        assertThat(later).containsExactly(b1, c1).inOrder()
        // The draft the session began as is gone, and so are the separator sheets.
        assertThat(rig.repository.document(draft)).isNull()
    }

    @Test
    fun a_separator_sheets_number_goes_to_the_document_after_it() = runTest {
        val pictures = Pictures()
        // The reader finds ASN00042 on pictures of one width and nothing on the others.
        val labelled = LumaImage(601, 840, SeparatorSheet.render(601, 840))
        val reader = object : BarcodeDecoder {
            override suspend fun isAvailable() = true

            override suspend fun decode(luma: ByteArray, width: Int, height: Int): List<BarcodeValue> =
                if (width == 601) listOf(code("ASN00042")) else emptyList()
        }
        val rig = picturesRig(pictures, reader)
        rig.shootPicture(pictures, ink)
        rig.shootPicture(pictures, labelled)
        rig.shootPicture(pictures, ink)

        rig.viewModel.onAction(CameraAction.Finish)

        // The documents are told apart by what they are, not by createdAt: the rig's clock gives both the same time, so an order
        // by it fell back on the fake store's map and the test passed or failed by chance.
        val first = rig.viewModel.uiState.value.finishedDocumentId!!
        val documents = rig.repository.observeLive().first()
        assertThat(documents).hasSize(2)
        assertThat(documents.single { it.id == first }.asn).isNull()
        assertThat(documents.single { it.id != first }.asn).isEqualTo(42L)
    }

    @Test
    fun a_stack_another_app_asked_for_stays_one_document_with_its_separators_in_it() = runTest {
        val pictures = Pictures()
        val rig = picturesRig(pictures, oneDocument = true)
        rig.shootPicture(pictures, ink)
        rig.shootPicture(pictures, separator)
        rig.shootPicture(pictures, ink)

        rig.viewModel.onAction(CameraAction.Finish)

        val state = rig.viewModel.uiState.value
        assertThat(state.canSplit).isFalse()
        assertThat(state.finishNotice!!.documents).isEqualTo(1)
        assertThat(rig.repository.pages(state.finishedDocumentId!!)).hasSize(3)
    }

    @Test
    fun a_stack_with_no_separator_is_one_document() = runTest {
        val pictures = Pictures()
        val plain = picturesRig(pictures)
        plain.shootPicture(pictures, ink)
        plain.shootPicture(pictures, ink)

        plain.viewModel.onAction(CameraAction.Finish)

        assertThat(plain.viewModel.uiState.value.finishNotice!!.documents).isEqualTo(1)
        assertThat(plain.repository.pages(plain.viewModel.uiState.value.finishedDocumentId!!)).hasSize(2)
    }

    @Test
    fun a_two_sided_stack_is_interleaved_and_the_blank_backs_are_taken_out_with_a_way_back() = runTest {
        val pictures = Pictures()
        val rig = picturesRig(pictures)
        rig.viewModel.onAction(CameraAction.ToggleDuplex)
        assertThat(rig.viewModel.uiState.value.duplexPhase).isEqualTo(DuplexPhase.FRONTS)
        val f1 = rig.shootPicture(pictures, ink)
        val f2 = rig.shootPicture(pictures, ink)
        val f3 = rig.shootPicture(pictures, ink)
        rig.viewModel.onAction(CameraAction.StartDuplexBacks)
        assertThat(rig.viewModel.uiState.value.duplexPhase).isEqualTo(DuplexPhase.BACKS)
        // The stack was turned over, so the backs come last sheet first; the back of sheet 2 is blank.
        val b3 = rig.shootPicture(pictures, ink)
        val b2 = rig.shootPicture(pictures, blank)
        val b1 = rig.shootPicture(pictures, ink)

        rig.viewModel.onAction(CameraAction.Finish)

        val documentId = rig.viewModel.uiState.value.finishedDocumentId!!
        assertThat(rig.repository.pages(documentId).map { it.id }).containsExactly(f1, b1, f2, f3, b3).inOrder()
        val removed = rig.viewModel.uiState.value.finishNotice!!.droppedBlanks
        assertThat(removed.map { it.id }).containsExactly(b2)
        // Undo puts it back where it was: after the second front.
        DocumentActions(rig.repository, TestDispatchers(eager = true)).restorePages(removed)
        assertThat(rig.repository.pages(documentId).map { it.id }).containsExactly(f1, b1, f2, b2, f3, b3).inOrder()
    }

    @Test
    fun blank_backs_wait_in_trash_and_undo_takes_them_back_from_there() = runTest {
        val pictures = Pictures()
        val rig = picturesRig(pictures, withTrash = true)
        rig.viewModel.onAction(CameraAction.ToggleDuplex)
        val f1 = rig.shootPicture(pictures, ink)
        val f2 = rig.shootPicture(pictures, ink)
        val f3 = rig.shootPicture(pictures, ink)
        rig.viewModel.onAction(CameraAction.StartDuplexBacks)
        val b3 = rig.shootPicture(pictures, ink)
        val b2 = rig.shootPicture(pictures, blank)
        val b1 = rig.shootPicture(pictures, ink)

        rig.viewModel.onAction(CameraAction.Finish)

        val state = rig.viewModel.uiState.value
        val documentId = state.finishedDocumentId!!
        val notice = state.finishNotice!!
        // The blank back is in Trash as a page row, so its files stay until the purge, and the document no longer has it.
        val item = trashItems.snapshot.single { it.kind == TrashKinds.PAGE }
        assertThat(item.ownerRef).isEqualTo(b2.value)
        assertThat(notice.droppedBlankItems.map { it.value }).containsExactly(item.id)
        assertThat(rig.repository.pages(documentId).map { it.id }).doesNotContain(b2)
        // Undo takes it back from Trash to its place, and no Trash row is left behind.
        val trash = trashOver(rig.repository, items = trashItems, handlers = setOf(pagesIn(rig.repository)))
        notice.droppedBlankItems.forEach { assertThat(trash.putBack(it)).isTrue() }
        assertThat(rig.repository.pages(documentId).map { it.id }).containsExactly(f1, b1, f2, b2, f3, b3).inOrder()
        assertThat(trashItems.snapshot.none { it.kind == TrashKinds.PAGE }).isTrue()
    }

    @Test
    fun blank_backs_that_cannot_be_dropped_stay_in_the_document_and_leave_no_trash_row_behind() = runTest {
        val pictures = Pictures()
        val rig = picturesRig(pictures, withTrash = true)
        rig.viewModel.onAction(CameraAction.ToggleDuplex)
        val f1 = rig.shootPicture(pictures, ink)
        val f2 = rig.shootPicture(pictures, ink)
        val f3 = rig.shootPicture(pictures, ink)
        rig.viewModel.onAction(CameraAction.StartDuplexBacks)
        val b3 = rig.shootPicture(pictures, ink)
        val b2 = rig.shootPicture(pictures, blank)
        val b1 = rig.shootPicture(pictures, ink)
        val documentId = rig.viewModel.uiState.value.session!!.documentId

        // The blank back's row cannot be deleted: the Trash row written for it must not be left behind, and the page must stay.
        rig.store.failOn(FakeDocumentStore.FakeWrite.DELETE_PAGE)
        rig.viewModel.onAction(CameraAction.Finish)

        val refused = rig.viewModel.uiState.value
        assertThat(refused.finishedDocumentId).isNull()
        assertThat(refused.lastErrorKey).isNotNull()
        assertThat(refused.busy).isFalse()
        assertThat(refused.session!!.pages.map { it.id }).containsExactly(f1, b1, f2, b2, f3, b3).inOrder()
        assertThat(rig.repository.pages(documentId).map { it.id }).containsExactly(f1, b1, f2, b2, f3, b3).inOrder()
        assertThat(trashItems.snapshot.none { it.kind == TrashKinds.PAGE }).isTrue()

        // Done again, with the writes allowed: the stack is saved with its blank back kept, and nothing is trashed.
        rig.store.clearFailures()
        rig.viewModel.onAction(CameraAction.Finish)
        assertThat(rig.viewModel.uiState.value.finishedDocumentId).isNotNull()
        assertThat(rig.repository.pages(documentId).map { it.id }).containsExactly(f1, b1, f2, b2, f3, b3).inOrder()
        assertThat(trashItems.snapshot.none { it.kind == TrashKinds.PAGE }).isTrue()
    }

    @Test
    fun coming_back_to_the_front_lets_go_of_a_focus_lock_taken_on_the_last_binding() = runTest {
        val rig = rig()
        rig.viewModel.onCameraState(
            CameraState.Previewing(sensorOrientationDegrees = 90, zoomRatio = 1f, maxZoomRatio = 4f, torchAvailable = true),
        )
        rig.viewModel.onAction(CameraAction.FocusAt(0.4f, 0.5f, lock = true))

        rig.viewModel.onLifecycleResumed()

        assertThat(rig.facade.lastFocus).isEqualTo(Triple(0.4f, 0.5f, false))
        assertThat(rig.viewModel.uiState.value.focusPoint!!.locked).isFalse()
    }

    /** A fresh folder for a draft's kept views, as the camera's private folder is for one app run. */
    private fun draftViewsDir(): DraftViewStore =
        DraftViewStore(java.nio.file.Files.createTempDirectory("draft-views").toFile())

    @Test
    fun a_two_sided_pass_and_the_book_start_come_back_with_the_draft_after_the_app_closes() = runTest {
        val views = draftViewsDir()
        val first = rig(draftViews = views)
        first.viewModel.onAction(CameraAction.ToggleDuplex)
        first.viewModel.onAction(CameraAction.SetBookStart(34))
        first.shoot()
        first.shoot()
        first.viewModel.onAction(CameraAction.StartDuplexBacks)
        first.viewModel.onAction(CameraAction.ToggleMultiDocument)
        val documentId = first.viewModel.uiState.value.session!!.documentId
        val fronts = first.viewModel.uiState.value.session!!.pages.map { it.id }

        // The app is killed and started again: a new view model resumes the same draft.
        val again = rig(resume = documentId, draftViews = views)

        val state = again.viewModel.uiState.value
        assertThat(state.duplexPhase).isEqualTo(DuplexPhase.BACKS)
        assertThat(state.frontPageIds).isEqualTo(fronts)
        assertThat(state.bookStartPage).isEqualTo(34)
        assertThat(state.multiDocument).isTrue()
        assertThat(state.lastErrorKey).isNull()
        // The fronts are this session's, so the pass counts them and the backs are told apart from them.
        assertThat(state.addedCount).isEqualTo(2)
        // The pass goes on: the next shot is a back, and finishing merges the stack.
        again.shoot()
        val back = again.viewModel.uiState.value.session!!.pages.last().id
        assertThat(again.viewModel.uiState.value.addedCount).isEqualTo(3)
        again.viewModel.onAction(CameraAction.Finish)
        val finished = again.viewModel.uiState.value
        assertThat(finished.finishedDocumentId).isNotNull()
        assertThat(finished.lastErrorKey).isNull()
        // A multi-document finish makes one document per page (splitEachPage), so the pages are found across the documents it made.
        assertThat(finished.finishNotice!!.documents).isEqualTo(3)
        val made = again.repository.observeLive().first().map { it.id }
        assertThat(made.flatMap { id -> again.repository.pages(id).map { it.id } }).containsExactlyElementsIn(fronts + back)
    }

    @Test
    fun a_pass_whose_sheets_are_no_longer_in_the_draft_is_not_restored_and_the_person_is_told() = runTest {
        val views = draftViewsDir()
        val first = rig(draftViews = views)
        first.shoot()
        val documentId = first.viewModel.uiState.value.session!!.documentId
        val kept = first.viewModel.uiState.value.session!!.pages.map { it.id }
        // The kept view names a sheet the draft does not hold (a page deleted after the view was kept, or a view from another draft).
        views.save(
            documentId,
            DraftView(DuplexPhase.BACKS, Duplex.BackOrder.REVERSED, listOf(PageId("gone")), bookStartPage = 1, multiDocument = false),
        )

        val again = rig(resume = documentId, draftViews = views)

        val state = again.viewModel.uiState.value
        // The draft's own page is an ordinary page, and the pass is not on.
        assertThat(state.duplexPhase).isEqualTo(DuplexPhase.OFF)
        assertThat(state.frontPageIds).isEmpty()
        assertThat(state.lastErrorKey).isEqualTo(TWO_SIDES_NOT_KEPT)
        assertThat(state.session!!.pages.map { it.id }).isEqualTo(kept)
        assertThat(state.addedCount).isEqualTo(0)
        again.shoot()
        assertThat(again.viewModel.uiState.value.session!!.pages).hasSize(2)
        assertThat(again.viewModel.uiState.value.addedCount).isEqualTo(1)
    }

    @Test
    fun a_back_pass_with_no_sheets_kept_is_not_restored_either() = runTest {
        val views = draftViewsDir()
        val first = rig(draftViews = views)
        first.shoot()
        val documentId = first.viewModel.uiState.value.session!!.documentId
        views.save(
            documentId,
            DraftView(DuplexPhase.BACKS, Duplex.BackOrder.REVERSED, emptyList(), bookStartPage = 1, multiDocument = false),
        )

        val again = rig(resume = documentId, draftViews = views)

        assertThat(again.viewModel.uiState.value.duplexPhase).isEqualTo(DuplexPhase.OFF)
        assertThat(again.viewModel.uiState.value.lastErrorKey).isEqualTo(TWO_SIDES_NOT_KEPT)
    }

    @Test
    fun the_backs_pass_cannot_start_before_a_front_is_taken_and_two_sides_cannot_be_dropped_mid_stack() = runTest {
        val pictures = Pictures()
        val rig = picturesRig(pictures)
        rig.viewModel.onAction(CameraAction.ToggleDuplex)

        rig.viewModel.onAction(CameraAction.StartDuplexBacks)
        assertThat(rig.viewModel.uiState.value.duplexPhase).isEqualTo(DuplexPhase.FRONTS)

        rig.shootPicture(pictures, ink)
        rig.viewModel.onAction(CameraAction.StartDuplexBacks)
        rig.viewModel.onAction(CameraAction.ToggleDuplex)
        assertThat(rig.viewModel.uiState.value.duplexPhase).isEqualTo(DuplexPhase.BACKS)
    }

    @Test
    fun the_two_sides_choice_sets_the_stack_and_its_order_in_one_step() = runTest {
        val camera = rig().viewModel

        camera.onAction(CameraAction.SetTwoSides(TwoSides.SHEET_BY_SHEET))
        assertThat(camera.uiState.value.duplexPhase).isEqualTo(DuplexPhase.FRONTS)
        assertThat(camera.uiState.value.backOrder).isEqualTo(Duplex.BackOrder.SAME)

        camera.onAction(CameraAction.SetTwoSides(TwoSides.TURN_STACK))
        assertThat(camera.uiState.value.duplexPhase).isEqualTo(DuplexPhase.FRONTS)
        assertThat(camera.uiState.value.backOrder).isEqualTo(Duplex.BackOrder.REVERSED)

        camera.onAction(CameraAction.SetTwoSides(TwoSides.ONE_SIDE))
        assertThat(camera.uiState.value.duplexPhase).isEqualTo(DuplexPhase.OFF)
    }

    @Test
    fun the_carousel_starts_with_the_five_everyday_modes_and_the_first_run_is_marked() = runTest {
        val everyday = rig().viewModel.uiState.value
        val firstRun = rig(firstRun = true).viewModel.uiState.value

        assertThat(everyday.pinnedModeIds).isEqualTo(CameraModeSettings.DEFAULT_PINNED)
        assertThat(everyday.firstRun).isFalse()
        assertThat(firstRun.firstRun).isTrue()
        assertThat(firstRun.pinnedModeIds).isEqualTo(CameraModeSettings.DEFAULT_PINNED)
    }

    /** A mode that is turned page by page, as the book modes are. */
    private val bookMode = object : ConfigOnlyCaptureMode(
        info = CaptureModeInfo(
            id = "book",
            titleKey = "capture_mode_book",
            defaultFilterId = "auto",
            defaultDocType = DocumentType.BOOK,
            sourceMode = SourceMode.BOOK,
        ),
        pageTurnCapture = true,
    ) {}

    @Test
    fun hands_free_takes_a_book_page_when_the_picture_settles_after_a_turn_and_not_before() = runTest {
        val rig = rig(registry = CaptureModeRegistry(listOf(mode, bookMode), defaultId = "document"))
        rig.viewModel.onAction(CameraAction.SelectMode("book"))
        rig.viewModel.onAction(CameraAction.ToggleHandsFree)
        assertThat(rig.viewModel.uiState.value.promptKey).isEqualTo("handsfree_turn")

        // The first page needs only a steady picture.
        rig.feed(variant = 0, frames = 10)
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(1)

        // The same page left in front of the camera is not taken again: no page was turned.
        rig.feed(variant = 0, frames = 30)
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(1)

        // A hand, a turning page, and the next page settling.
        rig.feed(variant = 1, frames = 1)
        rig.feed(variant = 2, frames = 1)
        rig.feed(variant = 1, frames = 1)
        rig.feed(variant = 2, frames = 1)
        rig.feed(variant = 1, frames = 10)
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(2)
    }

    @Test
    fun the_hands_free_switch_does_nothing_in_a_mode_that_is_not_turned_by_hand() = runTest {
        val rig = rig()
        rig.viewModel.onAction(CameraAction.ToggleHandsFree)

        rig.feed(variant = 0, frames = 14)

        // The ordinary window still applies: a second of steady frames is not enough.
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(0)
    }

    @Test
    fun a_hundred_page_book_is_taken_page_by_page_with_none_missed_or_doubled() = runTest {
        val rig = rig(registry = CaptureModeRegistry(listOf(mode, bookMode), defaultId = "document"))
        rig.viewModel.onAction(CameraAction.SelectMode("book"))
        rig.viewModel.onAction(CameraAction.ToggleHandsFree)

        // Each page: held, then a turn (three unsteady frames), then the next page settling. Every tenth page is held a long
        // while, as a reader pauses on a plate; nothing is taken twice for it.
        for (page in 3..102) {
            val held = if (page % 10 == 0) 40 else 9
            rig.feed(variant = page, frames = held)
            rig.feed(variant = 0, frames = 1)
            rig.feed(variant = page + 1000, frames = 1)
            rig.feed(variant = 0, frames = 1)
        }

        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(100)
    }

    @Test
    fun several_documents_mode_keeps_every_page_in_the_picture_and_makes_a_document_of_each() = runTest {
        val left = Quad(Point(0.05f, 0.1f), Point(0.45f, 0.1f), Point(0.45f, 0.9f), Point(0.05f, 0.9f))
        val right = Quad(Point(0.55f, 0.1f), Point(0.95f, 0.1f), Point(0.95f, 0.9f), Point(0.55f, 0.9f))
        detector.all = listOf(Detection(left, 0.9f, DetectionSource.ML), Detection(right, 0.8f, DetectionSource.ML))
        val pictures = Pictures()
        val rig = picturesRig(pictures)
        rig.viewModel.onAction(CameraAction.ToggleMultiDocument)

        rig.feed(variant = 0, frames = 2)
        assertThat(rig.viewModel.liveState.value.detectedQuads).hasSize(2)
        rig.shoot()

        // One press, two pages, each with its own outline.
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(2)
        val session = rig.viewModel.uiState.value.session!!
        val quads = rig.repository.pages(session.documentId).map { it.recipe.quad!!.topLeft.x }
        assertThat(quads[0]).isNotEqualTo(quads[1])

        rig.viewModel.onAction(CameraAction.Finish)

        val made = rig.repository.observeLive().first()
        assertThat(made).hasSize(2)
        assertThat(made.map { it.pageCount }).containsExactly(1, 1)
        assertThat(rig.viewModel.uiState.value.finishNotice!!.documents).isEqualTo(2)
    }

    @Test
    fun the_shutter_counts_down_only_where_auto_capture_waits_out_its_window() {
        val state = CameraUiState(modes = listOf(mode), activeModeId = "document", autoCapture = true)
        assertThat(state.countsDown).isTrue()
        // Continuous fires at the sharpest steady frame, with no window to count.
        assertThat(state.copy(continuous = true).countsDown).isFalse()
        assertThat(state.copy(autoCapture = false).countsDown).isFalse()
        // Hands-free counts nothing only in a mode that turns pages; elsewhere the switch does nothing.
        assertThat(state.copy(handsFree = true).countsDown).isTrue()
        val book = object : ConfigOnlyCaptureMode(
            info = CaptureModeInfo(
                id = "book",
                titleKey = "capture_mode_book",
                defaultFilterId = "magic_color",
                defaultDocType = DocumentType.BOOK,
                sourceMode = SourceMode.BOOK,
            ),
            pageTurnCapture = true,
        ) {}
        assertThat(CameraUiState(modes = listOf(book), activeModeId = "book", handsFree = true).countsDown).isFalse()
    }

    @Test
    fun several_documents_never_moves_a_page_s_outline_onto_its_neighbour() = runTest {
        // A rescue that put the first page's outline on the second made the second page twice and lost the first: the outline
        // stays on its own page, and the shot is held for a look.
        val left = Quad(Point(0.05f, 0.1f), Point(0.45f, 0.1f), Point(0.45f, 0.9f), Point(0.05f, 0.9f))
        val right = Quad(Point(0.55f, 0.1f), Point(0.95f, 0.1f), Point(0.95f, 0.9f), Point(0.55f, 0.9f))
        detector.all = listOf(Detection(left, 0.9f, DetectionSource.ML), Detection(right, 0.8f, DetectionSource.ML))
        val rig = rig(stillLuma = LumaImage(64, 48, ByteArray(64 * 48)), rescueTo = right)
        rig.viewModel.onAction(CameraAction.ToggleMultiDocument)

        rig.feed(variant = 0, frames = 2)
        rig.shoot()

        val check = rig.viewModel.uiState.value.cropCheck!!
        assertThat(check.doubtful).isTrue()
        assertThat(check.quad.topRight.x).isLessThan(0.5f)
        rig.viewModel.onAction(CameraAction.KeepCrop(check.quad))
        val session = rig.viewModel.uiState.value.session!!
        val lefts = rig.repository.pages(session.documentId).map { it.recipe.quad!!.topLeft.x }
        assertThat(lefts.count { it < 0.5f }).isEqualTo(1)
        assertThat(lefts.count { it > 0.5f }).isEqualTo(1)
    }

    @Test
    fun a_book_spread_is_cut_inside_what_the_viewfinder_showed_not_by_an_outline_of_one_page() = runTest {
        // The detector found one page of the two; the spread's crop is the viewfinder's part of the still, which the mode splits.
        val spread = object : ConfigOnlyCaptureMode(
            info = CaptureModeInfo(
                id = "book",
                titleKey = "capture_mode_book",
                defaultFilterId = "magic_color",
                defaultDocType = DocumentType.BOOK,
                sourceMode = SourceMode.BOOK,
            ),
        ) {
            override val cutsOwnCrop: Boolean get() = true
        }
        val onePage = Quad(Point(0.5f, 0.1f), Point(0.9f, 0.1f), Point(0.9f, 0.9f), Point(0.5f, 0.9f))
        detector.answer = Detection(onePage, 0.9f, DetectionSource.ML)
        val rig = rig(registry = CaptureModeRegistry(listOf(spread)), stillLuma = LumaImage(64, 48, ByteArray(64 * 48)))
        rig.facade.stillToReturn = CapturedStill(
            jpeg = byteArrayOf(1, 2, 3), width = 400, height = 300, rotationDegrees = 0,
            cropLeft = 80, cropTop = 0, cropRight = 320, cropBottom = 300,
        )
        rig.viewModel.onAnalysisFrame(frame(rig.viewModel))

        rig.shoot()

        val page = rig.viewModel.uiState.value.session!!.pages.single()
        val crop = rig.repository.page(page.id)!!.recipe.quad!!
        assertThat(crop.topLeft.x).isWithin(0.001f).of(0.2f)
        assertThat(crop.topRight.x).isWithin(0.001f).of(0.8f)
    }

    @Test
    fun without_the_switch_one_press_is_one_page_however_many_pages_are_in_the_picture() = runTest {
        val left = Quad(Point(0.05f, 0.1f), Point(0.45f, 0.1f), Point(0.45f, 0.9f), Point(0.05f, 0.9f))
        detector.all = listOf(Detection(left, 0.9f, DetectionSource.ML), Detection(left, 0.8f, DetectionSource.ML))
        val rig = rig()

        rig.feed(variant = 0, frames = 2)
        rig.shoot()

        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(1)
    }

    // ---------------------------------------------------------------- the shutter freed at once (R01a-003, R01b-010)

    /** A still the outline check can look at, and an outline it moves every outline to, so a settled page is told from an unsettled one. */
    private val stillPicture = LumaImage(64, 48, ByteArray(64 * 48))
    private val settled = Quad(Point(0.25f, 0.2f), Point(0.75f, 0.22f), Point(0.74f, 0.8f), Point(0.26f, 0.78f))

    private suspend fun Rig.cropOf(pageId: PageId): Quad? = repository.page(pageId)?.recipe?.quad

    @Test
    fun the_shutter_is_free_again_before_the_outline_is_found_and_the_page_is_settled_behind_it() = runTest {
        val hold = CompletableDeferred<Unit>()
        val rig = rig(stillLuma = stillPicture, rescueTo = settled, decodeHold = hold)

        rig.shoot()

        // The decode is held, so the outline is not found yet; the page is in the tray all the same, and the shutter is free.
        val state = rig.viewModel.uiState.value
        val first = state.session!!.pages.single().id
        assertThat(state.capturing).isFalse()
        assertThat(state.unsettledPageIds).containsExactly(first)
        assertThat(rig.cropOf(first)).isNotEqualTo(settled)
        // A second shot is taken at once, before the first page's outline: it queues behind it.
        rig.shoot()
        val pages = rig.viewModel.uiState.value.session!!.pages.map { it.id }
        assertThat(pages).hasSize(2)
        assertThat(rig.viewModel.uiState.value.unsettledPageIds).containsExactlyElementsIn(pages)

        hold.complete(Unit)

        assertThat(rig.viewModel.uiState.value.unsettledPageIds).isEmpty()
        pages.forEach { id ->
            val recipe = rig.repository.page(id)!!.recipe
            assertThat(recipe.quad).isEqualTo(settled)
            assertThat(recipe.capturedQuad).isEqualTo(settled)
        }
        // The order is the order the pages were taken in, whatever order they were settled in.
        assertThat(rig.repository.pages(rig.viewModel.uiState.value.session!!.documentId).map { it.id }).isEqualTo(pages)
    }

    @Test
    fun done_waits_for_the_pages_still_being_finished_and_drops_none() = runTest {
        val hold = CompletableDeferred<Unit>()
        val rig = rig(stillLuma = stillPicture, rescueTo = settled, decodeHold = hold)
        rig.shoot()
        rig.shoot()
        val pages = rig.viewModel.uiState.value.session!!.pages.map { it.id }

        rig.viewModel.onAction(CameraAction.Finish)

        // Busy, not finished: the screen shows the camera working and stays.
        assertThat(rig.viewModel.uiState.value.busy).isTrue()
        assertThat(rig.viewModel.uiState.value.finishedDocumentId).isNull()

        hold.complete(Unit)

        val documentId = rig.viewModel.uiState.value.finishedDocumentId!!
        assertThat(rig.viewModel.uiState.value.busy).isFalse()
        assertThat(rig.repository.pages(documentId).map { it.id }).isEqualTo(pages)
        assertThat(rig.repository.pages(documentId).map { it.recipe.quad }).containsExactly(settled, settled)
    }

    @Test
    fun a_page_deleted_while_it_is_being_finished_is_not_settled_and_its_undo_settles_it() = runTest {
        val hold = CompletableDeferred<Unit>()
        val rig = rig(stillLuma = stillPicture, rescueTo = settled, decodeHold = hold, withTrash = true)
        rig.shoot()
        rig.shoot()
        val (first, second) = rig.viewModel.uiState.value.session!!.pages.map { it.id }
        val documentId = rig.viewModel.uiState.value.session!!.documentId

        rig.viewModel.onAction(CameraAction.DeletePage(first))

        assertThat(rig.viewModel.uiState.value.unsettledPageIds).containsExactly(second)
        hold.complete(Unit)
        // The deleted page's work was dropped: nothing was written to it, and the page after it was settled.
        assertThat(rig.repository.pages(documentId).map { it.id }).containsExactly(second)
        assertThat(rig.cropOf(second)).isEqualTo(settled)
        assertThat(rig.viewModel.uiState.value.unsettledPageIds).isEmpty()

        // Undo: the page comes back from Trash, into its place, and is settled then.
        val trashed = rig.viewModel.uiState.value.trashedPage!!
        val trash = trashOver(rig.repository, items = trashItems, handlers = setOf(pagesIn(rig.repository)))
        assertThat(trash.putBack(trashed.itemId)).isTrue()
        rig.viewModel.onAction(CameraAction.PageBack(trashed.itemId))

        assertThat(rig.viewModel.uiState.value.session!!.pages.map { it.id }).containsExactly(first, second).inOrder()
        assertThat(rig.viewModel.uiState.value.unsettledPageIds).isEmpty()
        assertThat(rig.cropOf(first)).isEqualTo(settled)
    }

    @Test
    fun a_page_deleted_for_good_while_it_is_being_finished_takes_its_file_with_it() = runTest {
        val hold = CompletableDeferred<Unit>()
        val rig = rig(stillLuma = stillPicture, rescueTo = settled, decodeHold = hold)
        rig.shoot()
        val page = rig.viewModel.uiState.value.session!!.pages.single()

        rig.viewModel.onAction(CameraAction.DeletePage(page.id))
        hold.complete(Unit)

        assertThat(java.io.File(page.originalPath).exists()).isFalse()
        assertThat(rig.viewModel.uiState.value.session!!.pages).isEmpty()
        assertThat(rig.viewModel.uiState.value.unsettledPageIds).isEmpty()
    }

    @Test
    fun pages_moved_while_they_are_being_finished_keep_the_new_order() = runTest {
        val hold = CompletableDeferred<Unit>()
        val rig = rig(stillLuma = stillPicture, rescueTo = settled, decodeHold = hold)
        repeat(3) { rig.shoot() }
        val (a, b, c) = rig.viewModel.uiState.value.session!!.pages.map { it.id }

        rig.viewModel.onAction(CameraAction.MovePage(c, -1))
        hold.complete(Unit)

        val documentId = rig.viewModel.uiState.value.session!!.documentId
        assertThat(rig.viewModel.uiState.value.session!!.pages.map { it.id }).containsExactly(a, c, b).inOrder()
        assertThat(rig.repository.pages(documentId).map { it.id }).containsExactly(a, c, b).inOrder()
        assertThat(rig.repository.pages(documentId).map { it.recipe.quad }).containsExactly(settled, settled, settled)
    }

    @Test
    fun the_crop_check_is_asked_when_a_page_is_settled_and_a_retake_replaces_the_right_page() = runTest {
        val hold = CompletableDeferred<Unit>()
        val rig = rig(checkCrop = true, stillLuma = stillPicture, rescueTo = settled, decodeHold = hold)
        rig.shoot()
        // No check yet (the outline is not found), and the shutter takes the next page meanwhile.
        assertThat(rig.viewModel.uiState.value.cropCheck).isNull()
        rig.shoot()
        val (a, b) = rig.viewModel.uiState.value.session!!.pages.map { it.id }

        hold.complete(Unit)

        // The checks come in the order the pages were taken, one at a time; the camera takes nothing while one is open.
        assertThat(rig.viewModel.uiState.value.cropCheck!!.pageId).isEqualTo(a)
        assertThat(rig.viewModel.uiState.value.cropCheck!!.quad).isEqualTo(settled)
        rig.shoot()
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(2)
        // The first page is to be taken again; the second is after it, so the first waits in its place for the new shot.
        rig.viewModel.onAction(CameraAction.RetakeShot)
        assertThat(rig.viewModel.uiState.value.pendingRetake).isEqualTo(a)
        assertThat(rig.viewModel.uiState.value.cropCheck!!.pageId).isEqualTo(b)
        rig.viewModel.onAction(CameraAction.KeepCrop(settled))
        assertThat(rig.viewModel.uiState.value.unsettledPageIds).isEmpty()

        rig.shoot()
        // The retake is checked at the shutter, as a retake always was, and then takes the first page's place.
        val check = rig.viewModel.uiState.value.cropCheck!!
        rig.viewModel.onAction(CameraAction.KeepCrop(check.quad))

        val documentId = rig.viewModel.uiState.value.session!!.documentId
        val after = rig.repository.pages(documentId).map { it.id }
        assertThat(after).containsExactly(check.pageId, b).inOrder()
        assertThat(rig.viewModel.uiState.value.session!!.pages.map { it.id }).containsExactly(check.pageId, b).inOrder()
        assertThat(rig.viewModel.uiState.value.pendingRetake).isNull()
    }

    @Test
    fun a_retake_on_the_check_of_the_last_page_takes_it_out_of_the_tray() = runTest {
        val rig = rig(checkCrop = true, stillLuma = stillPicture)
        rig.shoot()
        val first = rig.viewModel.uiState.value.cropCheck!!.pageId
        rig.viewModel.onAction(CameraAction.KeepCrop(rig.viewModel.uiState.value.cropCheck!!.quad))
        rig.shoot()
        val second = rig.viewModel.uiState.value.cropCheck!!.pageId

        rig.viewModel.onAction(CameraAction.RetakeShot)

        val documentId = rig.viewModel.uiState.value.session!!.documentId
        assertThat(rig.viewModel.uiState.value.session!!.pages.map { it.id }).containsExactly(first)
        assertThat(rig.repository.pages(documentId).map { it.id }).containsExactly(first)
        assertThat(rig.repository.page(second)).isNull()
        assertThat(rig.viewModel.uiState.value.pendingRetake).isNull()
    }

    @Test
    fun done_pressed_before_a_check_is_asked_stops_when_that_check_sends_the_page_back() = runTest {
        val hold = CompletableDeferred<Unit>()
        val rig = rig(checkCrop = true, stillLuma = stillPicture, decodeHold = hold)
        rig.shoot()

        rig.viewModel.onAction(CameraAction.Finish)
        hold.complete(Unit)
        // The check is asked over the busy camera, and answered.
        assertThat(rig.viewModel.uiState.value.cropCheck).isNotNull()
        rig.viewModel.onAction(CameraAction.RetakeShot)

        // The page is to be taken again, so the session is not finished over it.
        assertThat(rig.viewModel.uiState.value.finishedDocumentId).isNull()
        assertThat(rig.viewModel.uiState.value.busy).isFalse()
        assertThat(rig.viewModel.uiState.value.session!!.pages).isEmpty()
    }

    @Test
    fun pages_left_unsettled_when_the_app_closed_are_settled_when_the_draft_is_reopened() = runTest {
        val hold = CompletableDeferred<Unit>()
        val first = rig(stillLuma = stillPicture, rescueTo = settled, decodeHold = hold)
        first.shoot()
        first.shoot()
        val documentId = first.viewModel.uiState.value.session!!.documentId
        val pages = first.viewModel.uiState.value.session!!.pages.map { it.id }
        // The process dies here: the originals and their rows are on disk, the outlines are not found, and the decode never returns.
        val persistence = CapturePersistence(first.repository, temp.store, TestDispatchers(eager = true))
        assertThat(persistence.resumeSession(documentId).getOrNull()!!.unsettled.keys).containsExactlyElementsIn(pages)
        assertThat(first.repository.pages(documentId).map { it.recipe.quad }).doesNotContain(settled)

        val again = rig(resume = documentId, stillLuma = stillPicture, rescueTo = settled)

        assertThat(again.viewModel.uiState.value.session!!.pages.map { it.id }).isEqualTo(pages)
        assertThat(again.viewModel.uiState.value.unsettledPageIds).isEmpty()
        assertThat(again.repository.pages(documentId).map { it.recipe.quad }).containsExactly(settled, settled)
        // Settled once: the notes are gone, so the next visit does not settle them again.
        assertThat(persistence.resumeSession(documentId).getOrNull()!!.unsettled).isEmpty()
    }

    @Test
    fun a_picture_that_cannot_be_read_behind_the_shutter_is_said_on_its_page_and_the_session_goes_on() = runTest {
        // No still to look at: the decoder cannot read these few bytes.
        val rig = rig()
        rig.shoot()
        val page = rig.viewModel.uiState.value.session!!.pages.single().id

        assertThat(rig.viewModel.uiState.value.pageProblems[page]).isEqualTo(PAGE_UNREADABLE)
        assertThat(rig.viewModel.uiState.value.unsettledPageIds).isEmpty()
        // The page keeps the crop it was kept with (what the viewfinder showed), as a shot whose still could not be read always did.
        assertThat(rig.cropOf(page)).isNotNull()
        // The session goes on: the next shot is taken, and the page's retake offer is dismissed like the quality one.
        rig.shoot()
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(2)
        rig.viewModel.onAction(CameraAction.DismissQuality(page))
        assertThat(rig.viewModel.uiState.value.pageProblems).doesNotContainKey(page)
    }

    @Test
    fun a_two_sided_stack_shot_faster_than_it_is_finished_is_still_interleaved() = runTest {
        val hold = CompletableDeferred<Unit>()
        val rig = rig(stillLuma = stillPicture, rescueTo = settled, decodeHold = hold)
        rig.viewModel.onAction(CameraAction.ToggleDuplex)
        rig.shoot()
        rig.shoot()
        val (f1, f2) = rig.viewModel.uiState.value.session!!.pages.map { it.id }
        // The fronts are not settled yet when the stack is turned over: the pass still knows them.
        rig.viewModel.onAction(CameraAction.StartDuplexBacks)
        assertThat(rig.viewModel.uiState.value.frontPageIds).containsExactly(f1, f2).inOrder()
        rig.shoot()
        rig.shoot()
        val (b2, b1) = rig.viewModel.uiState.value.session!!.pages.drop(2).map { it.id }

        rig.viewModel.onAction(CameraAction.Finish)
        hold.complete(Unit)

        val documentId = rig.viewModel.uiState.value.finishedDocumentId!!
        assertThat(rig.repository.pages(documentId).map { it.id }).containsExactly(f1, b1, f2, b2).inOrder()
    }

    @Test
    fun modes_whose_next_step_reads_the_outline_still_keep_the_shot_whole_at_the_shutter() = runTest {
        // A retake asked from the review replaces its page and leaves: it is never left unsettled.
        val first = rig()
        first.shoot()
        val documentId = first.viewModel.uiState.value.session!!.documentId
        val old = first.viewModel.uiState.value.session!!.pages.single().id
        val hold = CompletableDeferred<Unit>()
        val retake = rig(resume = documentId, retake = old, stillLuma = stillPicture, rescueTo = settled, decodeHold = hold)

        retake.shoot()

        // Held at the decode: the shutter stays busy and nothing joins the tray until the outline is found.
        assertThat(retake.viewModel.uiState.value.capturing).isTrue()
        assertThat(retake.viewModel.uiState.value.unsettledPageIds).isEmpty()
        hold.complete(Unit)
        val after = retake.repository.pages(documentId).single()
        assertThat(after.id).isNotEqualTo(old)
        assertThat(after.recipe.quad).isEqualTo(settled)
        assertThat(retake.viewModel.uiState.value.finishedDocumentId).isEqualTo(documentId)
    }

    // ---------------------------------------------------------------- device round DT2

    @Test
    fun a_press_while_the_last_shot_is_in_flight_is_kept_and_taken_once_it_is_kept() = runTest {
        // DT2-002: five quick presses gave one page, the four made while the first shot was taken and written were dropped silently.
        val rig = rig()
        val hold = CompletableDeferred<Unit>()
        rig.facade.pictureHold = hold

        rig.shoot()
        repeat(4) { rig.shoot() }

        // The first shot is still in flight: one press is queued (the shutter shows busy), the rest add nothing.
        assertThat(rig.viewModel.uiState.value.capturing).isTrue()
        assertThat(rig.viewModel.uiState.value.shotQueued).isTrue()
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(0)

        hold.complete(Unit)

        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(2)
        assertThat(rig.viewModel.uiState.value.shotQueued).isFalse()
        assertThat(rig.viewModel.uiState.value.capturing).isFalse()
    }

    @Test
    fun a_press_queued_over_a_shot_that_opened_its_crop_check_is_let_go_with_the_answer() = runTest {
        // The person answered the check; a shot after the answer would be one they did not ask for.
        // Several documents keeps the shot whole at the shutter; a doubtful outline opens its check there.
        val rig = rig(stillLuma = stillPicture, doubtful = true)
        rig.viewModel.onAction(CameraAction.ToggleMultiDocument)
        val hold = CompletableDeferred<Unit>()
        rig.facade.pictureHold = hold
        rig.shoot()
        rig.shoot()
        hold.complete(Unit)
        val check = rig.viewModel.uiState.value.cropCheck!!
        rig.viewModel.onAction(CameraAction.KeepCrop(check.quad))

        assertThat(rig.viewModel.uiState.value.shotQueued).isFalse()
        assertThat(rig.viewModel.uiState.value.pageCount).isEqualTo(1)
    }

    @Test
    fun a_card_sheet_is_composed_at_done_from_the_settled_sides() = runTest {
        // DT2-017: the sides are composed when the session finishes; with the outline found behind the shutter, Done waits for it,
        // so the sheet is made from each side's settled crop and never from the outline it was kept with.
        val seen = mutableListOf<Quad?>()
        val card = object : ConfigOnlyCaptureMode(
            info = CaptureModeInfo(
                id = "idcard",
                titleKey = "capture_mode_idcard",
                defaultFilterId = "id_card",
                defaultDocType = DocumentType.ID_CARD,
                sourceMode = SourceMode.ID_CARD,
            ),
            pagesPerItem = 2,
        ) {
            override suspend fun onSessionFinished(context: CaptureContext) {
                context.capturedThisSession().forEach { seen += context.cropOf(it) }
            }
        }
        val hold = CompletableDeferred<Unit>()
        val rig = rig(
            registry = CaptureModeRegistry(listOf(card)),
            stillLuma = stillPicture,
            rescueTo = settled,
            decodeHold = hold,
        )
        rig.shoot()
        rig.shoot()

        rig.viewModel.onAction(CameraAction.Finish)
        assertThat(seen).isEmpty()
        hold.complete(Unit)

        assertThat(seen).containsExactly(settled, settled)
        assertThat(rig.viewModel.uiState.value.finishedDocumentId).isNotNull()
    }

    @Test
    fun several_documents_says_it_made_one_document_per_page() = runTest {
        // DT2-019: by design each page becomes a document of its own (M1 1.18-01); the message says so, not "at the separator sheets".
        val rig = rig()
        rig.viewModel.onAction(CameraAction.ToggleMultiDocument)
        rig.shoot()
        rig.shoot()

        rig.viewModel.onAction(CameraAction.Finish)

        val notice = rig.viewModel.uiState.value.finishNotice!!
        assertThat(notice.documents).isEqualTo(2)
        assertThat(notice.onePerPage).isTrue()
    }
}

/** How long the barcode test waits for the history write before calling it lost. */
private const val HISTORY_WAIT_MS = 5_000L
