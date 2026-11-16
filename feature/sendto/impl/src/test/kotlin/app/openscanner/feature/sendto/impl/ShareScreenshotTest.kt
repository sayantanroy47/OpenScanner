// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExporterRegistry
import app.openscanner.core.domain.export.OriginalPageSource
import app.openscanner.core.domain.export.PresetRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.ocr.OcrRecord
import app.openscanner.core.domain.ocr.OcrSaver
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.Point
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.SCREENSHOT_NOW
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import app.openscanner.engine.ocr.OcrDocumentCodec
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.feature.sendto.api.DestinationPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The share sheet in every variant of the matrix (M1 plan 1.1-11).
 *
 * The sheet's content is a format row, a preset list, an options switch and the real artifact size, none of
 * which needs an exporter to *draw* — the estimate comes from the page source's byte counts. So this test
 * supplies an empty [ExporterRegistry] and a real [OriginalPageSource] over the fake store, which is enough
 * for the layout and keeps the baseline away from Phase 11's encoding work.
 *
 * ## One state, and why
 *
 * The values that change the layout — format, page range, the searchable-text switch — are all one action
 * away rather than one state away, and reaching them means driving the semantics tree under
 * `ParameterizedRobolectricTestRunner`, where the captured frame is the whole assertion. The sheet's default
 * state is what this pins; `ShareViewModel` has its own tests for what the actions do.
 *
 * The share-safe offer (FR-SND-018) is a second state the sheet can be in, and it is captured here because it
 * is the one a person sees before the share button. Its baseline is recorded by the orchestrator's build pass.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShareScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @get:Rule
    val temp = TemporaryFileStoreRule()

    @Test
    fun shareSheet() {
        captureSheet(name = "share_sheet", recognisedLines = null)
    }

    @Test
    fun shareSheetWithPersonalItems() {
        captureSheet(name = "share_sheet_personal_items", recognisedLines = PERSONAL_PAGE)
    }

    private fun captureSheet(name: String, recognisedLines: List<String>?) {
        val store = FakeDocumentStore()
        val dispatchers = TestDispatchers(eager = true)
        val repository = DocumentRepository(
            documents = store.documents,
            pages = store.pages,
            versions = store.versions,
            fileStore = temp.store,
            dispatchers = dispatchers,
            now = { SCREENSHOT_NOW },
        )
        val documentId = seedDocument(store)
        // Three pages of 40 KB each, so the sheet's size line is a real number rather than zero. The bytes
        // are written because the page source measures files on disk.
        runBlocking {
            repeat(3) { index -> addPage(repository, documentId, index, bytes = 40_000) }
            if (recognisedLines != null) {
                val first = repository.pages(documentId).first()
                temp.store.ocrFile(documentId, first.id).apply { parentFile?.mkdirs() }
                    .writeText(OcrDocumentCodec.encode(recognised(recognisedLines)))
            }
        }

        val exportDocument = ExportDocument(
            exporters = ExporterRegistry(emptyList()),
            fileStore = temp.store,
            pageSource = OriginalPageSource(temp.store, { document -> repository.pages(document.id) }, dispatchers),
            dispatchers = dispatchers,
        )
        val ocr = OcrJob(
            recognizers = RecognizerRegistry(emptyList()),
            fileStore = temp.store,
            save = object : OcrSaver {
                override suspend fun save(record: OcrRecord): OsResult<Unit> = OsResult.success(Unit)
            },
            dispatchers = dispatchers,
        )

        // The screen builds its ViewModel from the graph now (1.1-19 step 5), so the test supplies the
        // factory through the same seam the shell uses. The ViewModel is the real one; the template is
        // passed explicitly, which is the thing the graph binding replaced.
        val factory = TestViewModelFactory(
            ShareViewModel::class to {
                val presets = PresetRepository(store.exportPresets, dispatchers)
                val sendTo = SettingsStoreFactory(
                    context = ApplicationProvider.getApplicationContext<Application>(),
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                ).create("sendto", SendToSettings.serializer(), SendToSettings.Default)
                ShareViewModel(
                    documentId,
                    emptyList(),
                    null,
                    repository,
                    exportDocument,
                    DEFAULT_TEMPLATE,
                    presets,
                    sendTo,
                    ocr,
                    FakeSendSource(temp.cacheDir),
                )
            },
            // The destination row (phase 2.4). This build's test offers no destination, so the row draws nothing and the
            // share sheet's baseline is unchanged; the ViewModel still resolves, which is what the screen needs.
            SendTargetsViewModel::class to {
                val sendSettings = settingsStore()
                SendTargetsViewModel(
                    uploads = emptySet(),
                    intents = emptySet(),
                    queue = sendQueueOf(
                        queue = UploadQueueRepository(FakeUploadJobDao(), dispatchers),
                        destinations = emptySet(),
                        source = FakeSendSource(java.io.File(System.getProperty("java.io.tmpdir").orEmpty())),
                        settings = sendSettings,
                        scheduler = RecordingScheduler(),
                    ),
                    settings = sendSettings,
                    policy = DestinationPolicy.ALLOW_ALL,
                    profiles = profileStore(),
                )
            },
        )
        screenshot.setContent {
            LocalViewModelFactoryProvider(factory) {
                ShareScreen(
                    documentId = documentId,
                    onDismiss = {},
                    onRunRecipe = {},
                )
            }
        }
        screenshot.capture(name)
    }

    private fun seedDocument(store: FakeDocumentStore): DocumentId {
        val documentId = Ids.document()
        store.seedDocument(
            DocumentEntity(
                id = documentId.value,
                kind = "SCAN",
                title = "Invoice March",
                docType = "document",
                typeConfidence = null,
                pageCount = 3,
                sizeBytes = 120_000,
                pinned = false,
                color = null,
                sourceMode = "document",
                processingState = "IDLE",
                createdAt = UPDATED_AT,
                updatedAt = UPDATED_AT,
                trashedAt = null,
                isDraft = false,
            ),
        )
        return documentId
    }

    private suspend fun addPage(
        repository: DocumentRepository,
        documentId: DocumentId,
        index: Int,
        bytes: Int,
    ) {
        val pageId = Ids.page()
        val file = temp.store.originalFile(documentId, pageId)
        file.parentFile?.mkdirs()
        file.writeBytes(ByteArray(bytes) { (it % 251).toByte() })
        repository.addPage(
            documentId = documentId,
            originalPath = file.absolutePath,
            originalHash = "hash-$index",
            engineVersion = "test",
            pageId = pageId,
        )
    }

    /** A page's recognised text, one line of words per entry, each word boxed where a recogniser would put it. */
    private fun recognised(lines: List<String>): OcrPageResult = OcrPageResult(
        pageId = "recognised",
        lines = lines.mapIndexed { row, text ->
            OcrLine(
                words = text.split(' ').filter { it.isNotEmpty() }.mapIndexed { column, word ->
                    val left = 0.1f + column * 0.08f
                    val top = 0.2f + row * 0.05f
                    OcrWord(
                        text = word,
                        corners = listOf(
                            Point(left, top),
                            Point(left + 0.07f, top),
                            Point(left + 0.07f, top + 0.03f),
                            Point(left, top + 0.03f),
                        ),
                        confidence = 0.95f,
                        lineIndex = row,
                    )
                },
            )
        },
        languageTag = "en",
        engine = "test",
        engineVersion = "1",
    )

    companion object {
        private const val UPDATED_AT = 1_760_000_000_000L

        /**
         * The default the composition root passes; the sheet shows it in the filename field. No date: the name is drawn in the
         * sheet, and a baseline must not change from one day to the next.
         */
        private const val DEFAULT_TEMPLATE = "{title}"

        /** The first page of the personal-items capture: a card number and an IBAN the check finds, as the recogniser would read them. */
        private val PERSONAL_PAGE = listOf(
            "Card 4111 1111 1111 1111",
            "IBAN GB82 WEST 1234 5698 7654 32",
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
