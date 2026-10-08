// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.app.Application
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.core.common.DeviceTierDetector
import app.openscanner.core.data.barcode.BarcodeHistory
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.data.ocr.OcrStore
import app.openscanner.core.database.DatabaseFactory
import app.openscanner.core.database.OpenScannerDatabase
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageOperations
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExporterRegistry
import app.openscanner.core.domain.export.JpegExporter
import app.openscanner.core.domain.export.LongImageExporter
import app.openscanner.core.domain.export.PdfDocumentExporter
import app.openscanner.core.domain.export.RenderedPageSource
import app.openscanner.core.domain.export.TextExporter
import app.openscanner.core.domain.export.ZipExporter
import app.openscanner.core.domain.filter.FilterRegistry
import app.openscanner.core.domain.imaging.ComposeStep
import app.openscanner.core.domain.imaging.FilterStep
import app.openscanner.core.domain.imaging.FilterSwatches
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.domain.imaging.PlatformThumbnailWriter
import app.openscanner.core.domain.imaging.RenderPipeline
import app.openscanner.core.domain.imaging.RotateStep
import app.openscanner.core.domain.imaging.SheetComposer
import app.openscanner.core.domain.imaging.StillDetector
import app.openscanner.core.domain.imaging.WarpStep
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.pipeline.DocumentPipeline
import app.openscanner.core.domain.pipeline.OcrPageTextStage
import app.openscanner.core.domain.pipeline.OrientationStage
import app.openscanner.core.domain.pipeline.PipelineScheduler
import app.openscanner.core.domain.pipeline.PipelineWorker
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.domain.trash.TrashPurgeWorker
import app.openscanner.core.domain.trash.TrashScheduler
import app.openscanner.core.domain.work.WorkerRegistry
import app.openscanner.core.domain.work.Workers
import app.openscanner.core.flags.DataStoreFlagStore
import app.openscanner.core.flags.FlagStore
import app.openscanner.core.flags.createFlagStore
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.AppNavigatorImpl
import app.openscanner.core.security.EgressAuditLog
import app.openscanner.core.security.EgressClient
import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.core.security.LanguagePackManager
import app.openscanner.engine.barcode.BarcodeDecoder
import app.openscanner.engine.barcode.zxing.ZxingBarcodeDecoder
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.LkQuadTracker
import app.openscanner.engine.imaging.PageOrientationClassifier
import app.openscanner.engine.imaging.TrackedDetector
import app.openscanner.engine.imaging.ml.MlDocumentDetector
import app.openscanner.engine.imaging.ml.MlOrientationClassifier
import app.openscanner.engine.imaging.ml.PageCornerModel
import app.openscanner.engine.imaging.native.AndroidImageOps
import app.openscanner.engine.imaging.native.ClassicDocumentDetector
import app.openscanner.engine.ml.onnx.OrtRuntime
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.paddle.PaddleRecognizer
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.mupdf.HandwrittenPdfExporter
import app.openscanner.feature.camera.contract.CameraLauncher
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.impl.CameraLauncherImpl
import app.openscanner.feature.camera.impl.facade.CameraXFacade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * The composition root (ARD 5.1, `app`).
 *
 * ADR-0008 picks a compile-time dependency graph, and the ARD's own principle 6 says to prefer
 * boring, well-supported tooling and to build only what differentiates the product. AGP 9 compiles
 * Kotlin itself and exposes no `kotlin` Gradle extension, which is the extension every third-party
 * graph plugin (Metro, Hilt) needs at apply time, so the graph is written by hand instead: one file,
 * no code generation, no annotation processing, and a cold start that pays nothing until a screen
 * asks for something.
 *
 * Everything is `by lazy`: a dependency is built on first use, so `Application.onCreate` stays free
 * of work (ARD 16). Features never see each other (ARD 5.2): each receives what it needs through its
 * own constructor.
 */
class AppContainer(private val application: Application) {
    val dispatchers: AppDispatchers by lazy { DefaultAppDispatchers() }

    /** A process-lifetime scope for work that must outlive a screen. */
    val applicationScope: CoroutineScope by lazy { CoroutineScope(SupervisorJob() + dispatchers.io) }

    val settingsStoreFactory: SettingsStoreFactory by lazy {
        SettingsStoreFactory(context = application, scope = applicationScope)
    }

    val flagStore: FlagStore by lazy { createFlagStore(settingsStoreFactory) }

    val database: OpenScannerDatabase by lazy { DatabaseFactory.create(application) }

    val fileStore: FileStore by lazy {
        FileStore(
            filesDir = application.filesDir,
            cacheDir = application.cacheDir,
            dispatchers = dispatchers,
        )
    }

    val documentRepository: DocumentRepository by lazy {
        DocumentRepository(
            documents = database.documentDao(),
            pages = database.pageDao(),
            versions = database.versionDao(),
            fileStore = fileStore,
            dispatchers = dispatchers,
            search = database.searchDao(),
        )
    }

    /**
     * The text recogniser: PaddleOCR's PP-OCRv5 mobile models on ONNX Runtime, from the assets (M1 1.8-02). Its only
     * entry in the registry today; the packs of 1.9 add the other scripts as more entries.
     */
    val recognizerRegistry: RecognizerRegistry by lazy {
        RecognizerRegistry(
            listOf(
                PaddleRecognizer(
                    runtime = ortRuntime,
                    dispatchers = dispatchers,
                    readFile = { path -> application.assets.open(path).use { it.readBytes() } },
                ),
            ),
        )
    }

    /**
     * The languages text is read in, most preferred first: the phone's own, then English as the Latin-script fallback.
     * The recogniser takes the first it can read; the packs of task 1.9 widen what it can, and a smarter choice (from
     * what the page itself looks like) comes with them.
     */
    private fun recognitionLanguages(): List<String> {
        val locales = application.resources.configuration.locales
        return (0 until locales.size()).map { locales[it].toLanguageTag() } + "en"
    }

    /** Records a page's text and indexes it for search (M1 1.8-05, 1.8-08). */
    val ocrStore: OcrStore by lazy {
        OcrStore(
            results = database.ocrResultDao(),
            search = database.searchDao(),
            pages = database.pageDao(),
            documents = database.documentDao(),
            dispatchers = dispatchers,
        )
    }

    /** Reads a page's text and keeps the result; the pipeline, the page text sheet and TXT export all use it. */
    val ocrJob: OcrJob by lazy {
        OcrJob(
            recognizers = recognizerRegistry,
            fileStore = fileStore,
            save = { record ->
                ocrStore.save(
                    pageId = record.pageId,
                    engine = record.engine,
                    engineVersion = record.engineVersion,
                    languageTag = record.languageTag,
                    resultPath = record.resultPath,
                    meanConfidence = record.meanConfidence,
                    userEdited = record.userEdited,
                    text = record.text,
                )
            },
            dispatchers = dispatchers,
            languageTags = ::recognitionLanguages,
        )
    }

    val documentActions: DocumentActions by lazy {
        DocumentActions(documentRepository, dispatchers, pipelineScheduler)
    }

    /** Page operations that each return their own undo (M1 1.5-12). */
    val pageOperations: PageOperations by lazy { PageOperations(documentRepository, pipelineScheduler) }

    /** Page detection on a still picture, for the review screen's Auto and corner snapping (1.5-06). */
    val stillDetector: StillDetector by lazy { StillDetector(detectorRegistry, dispatchers) }

    /** Enqueues the background render and thumbnail work for a document (D5). */
    val pipelineScheduler: PipelineScheduler by lazy { PipelineScheduler(application) }

    /** The document pipeline: render, then thumbnail, idempotently (M1 1.5-03). */
    val documentPipeline: DocumentPipeline by lazy {
        DocumentPipeline(
            repository = documentRepository,
            renderer = pageRenderer,
            thumbnails = PlatformThumbnailWriter(documentRepository),
            orientation = OrientationStage(imageOps::analyse, orientationClassifier),
            text = OcrPageTextStage(ocrJob),
        )
    }

    /** Which way up a page is: PaddleOCR's four-class document orientation model (M1 1.6-09). */
    val orientationClassifier: PageOrientationClassifier by lazy {
        MlOrientationClassifier(
            runtime = ortRuntime,
            modelBytes = { application.assets.open(MlOrientationClassifier.ASSET_PATH).use { it.readBytes() } },
            onUnavailable = { reason ->
                android.util.Log.w("OpenScannerOrientation", "Orientation model unavailable: $reason")
            },
        )
    }

    /** Where captured pages land; the draft-session rules live here (FR-CAP-011). */
    val capturePersistence: CapturePersistence by lazy {
        CapturePersistence(documentRepository, fileStore, dispatchers)
    }

    /** Every capture mode this build ships (ADR-0014). */
    val captureModes: CaptureModeRegistry by lazy {
        app.openscanner.app.shell.captureModeRegistry()
    }

    /**
     * The PDF engine. Phase 4 wires the in-tree writer; Phase 13 swaps in the MuPDF-backed one
     * (ADR-0002), and this is the single line that changes.
     */
    val pdfExporter: PdfExporter by lazy { HandwrittenPdfExporter(dispatchers) }

    /** Every export format this build can produce (ADR-0014). */
    val exporters: ExporterRegistry by lazy {
        ExporterRegistry(
            listOf(
                PdfDocumentExporter(pdfExporter, dispatchers),
                JpegExporter(dispatchers),
                ZipExporter(dispatchers),
                LongImageExporter(dispatchers),
                TextExporter(dispatchers) { document, index ->
                    documentRepository.pages(document.id).getOrNull(index)?.let { ocrJob.textOf(it) }
                },
            ),
        )
    }

    /** The one export entry point share, save and print all use (ARD 13.1). */
    val exportDocument: ExportDocument by lazy {
        ExportDocument(
            exporters = exporters,
            fileStore = fileStore,
            pageSource = RenderedPageSource(
                renderer = pageRenderer,
                pagesOf = { document -> documentRepository.pages(document.id) },
                dispatchers = dispatchers,
            ),
            dispatchers = dispatchers,
        )
    }

    /**
     * The imaging operations. One instance serves the renderer, the detector's filter path and the
     * preview thumbnails, so the decode bounds and the encoder quality are decided in one place.
     */
    val imageOps: ImageOps by lazy { AndroidImageOps(dispatchers) }

    /** The render pipeline's own steps, in the order ARD 8 fixes (ADR-0014). */
    val renderPipeline: RenderPipeline by lazy {
        RenderPipeline(
            listOf(
                WarpStep(imageOps),
                RotateStep(imageOps),
                FilterStep(imageOps),
                ComposeStep(imageOps),
            ),
        )
    }

    /** Page renders, cached by recipe hash and engine versions (ARD 7.4). */
    val filterSwatches: FilterSwatches by lazy { FilterSwatches(pageRenderer, imageOps, fileStore, dispatchers) }

    /** The barcode reader on zxing-cpp (M1 1.7-07); one instance, because it holds no state worth recreating. */
    val barcodeDecoder: BarcodeDecoder by lazy { ZxingBarcodeDecoder(dispatchers) }

    /** The log of what the barcode mode read (M1 1.7-09). */
    val barcodeHistory: BarcodeHistory by lazy { BarcodeHistory(database.barcodeScanDao(), dispatchers) }

    val sheetComposer: SheetComposer by lazy {
        SheetComposer(pageRenderer, imageOps, documentRepository, fileStore, dispatchers)
    }

    val pageRenderer: PageRenderer by lazy {
        PageRenderer(fileStore = fileStore, pipeline = renderPipeline, dispatchers = dispatchers)
    }

    /** ONNX Runtime, configured once for this device (D4); every model engine opens its sessions here. */
    val ortRuntime: OrtRuntime by lazy { OrtRuntime(DeviceTierDetector.detect(application)) }

    /**
     * Page detection: the learned detector, tracked between passes, is the default on every tier. The classic
     * detector answers only when the learned one cannot run (a model that fails its hash, or a session ONNX
     * Runtime refuses), and the reason is logged when that happens (FR-CAP-002, M1 1.3-11).
     */
    val detectorRegistry: DetectorRegistry by lazy {
        val learned = MlDocumentDetector(
            runtime = ortRuntime,
            modelBytes = { application.assets.open(PageCornerModel.ASSET_PATH).use { it.readBytes() } },
            onUnavailable = { reason ->
                android.util.Log.w(
                    "OpenScannerDetector",
                    "Learned page detector unavailable, using the classic one: $reason",
                )
            },
        )
        DetectorRegistry(
            detectors = listOf(TrackedDetector(learned, LkQuadTracker()), ClassicDocumentDetector()),
            preferMl = true,
        )
    }

    /**
     * The egress ledger, and the policy that decides what may leave.
     *
     * The consent is held in memory and defaults to [EgressConsent.None], which is what a fresh install
     * is: nothing leaves until the user turns something on. Persisting the user's choice is Phase 13's
     * settings work; what matters here is that the *absence* of a stored choice is refusal rather than
     * permission.
     */
    private val egressConsent = kotlinx.coroutines.flow.MutableStateFlow(EgressConsent.None)

    val egressAuditLog: EgressAuditLog by lazy { InMemoryEgressAuditLog() }

    val egressClient: EgressClient by lazy {
        EgressClient(egressAuditLog, dispatchers) { egressConsent.value }
    }

    /** Changes what may leave the device, which only the privacy screen calls. */
    fun setEgressConsent(consent: EgressConsent) {
        egressConsent.value = consent
    }

    val languagePacks: LanguagePackManager by lazy {
        LanguagePackManager(
            egress = egressClient,
            dispatchers = dispatchers,
            config = object : LanguagePackManager.Config {
                override fun packDirectory(languageTag: String): File =
                    File(File(application.filesDir, "models"), languageTag)

                override fun installedTags(): Set<String> =
                    File(application.filesDir, "models").listFiles()
                        ?.filter { it.isDirectory }
                        ?.map { it.name }
                        ?.toSet()
                        .orEmpty()

                override suspend fun fetch(url: String): ByteArray {
                    // No HTTP client is constructed in this build: `foss` declares no INTERNET
                    // permission, so a fetch would fail in the platform, and the failure is reported
                    // rather than hidden behind a client that could never work.
                    error("This build has no network access")
                }
            },
            scope = applicationScope,
        )
    }

    /**
     * The library search (FR-SRCH-001).
     *
     * It reads the FTS index the OCR job writes, so a page becomes findable the moment its text is
     * recognised rather than when a separate indexing pass runs.
     */
    val searchProvider: SearchProvider by lazy {
        SearchProvider(database.searchDao(), dispatchers)
    }

    /**
     * The filters this build has (FR-EDT-004).
     *
     * Built from the defaults rather than assembled here, so a filter is a module's contribution and not
     * an entry in this file. The review screen's strip renders whatever is in it.
     */
    val filterRegistry: FilterRegistry by lazy { FilterRegistry.defaults() }

    val navigator: AppNavigator by lazy { AppNavigatorImpl() }

    /** The camera's public contract, so the library can open the viewfinder. */
    val cameraLauncher: CameraLauncher by lazy {
        CameraLauncherImpl()
    }

    /**
     * The workers this app can run (1.1-17, ARD-0008).
     *
     * **Built here, in `init`, rather than lazily.** `Configuration.Provider` reads this when WorkManager is
     * first needed, and a lazy value would mean a worker registered only if some earlier screen happened to
     * touch the container — the kind of ordering dependency whose failure mode is a background job that
     * silently never runs. Registering during construction removes the question.
     *
     * Each worker's resolver comes from the worker's own file, so adding a worker is one line here and one
     * file there.
     */
    val workerRegistry: WorkerRegistry = run {
        // Cast rather than a constructor parameter, because the graph *takes* this container as its input:
        // passing the graph in would be a cycle. The cast cannot fail — this class is only ever constructed
        // by `OpenScannerApplication`, which the manifest declares as the application class — and the
        // alternative, a settable lateinit, would trade a cast for a field that can be read before it is set.
        val app = application as? app.openscanner.app.OpenScannerApplication
        Workers.register(
            TrashPurgeWorker::class.java,
            TrashPurgeWorker.resolver { app?.graphOrNull()?.documentActionsAccessor },
        )
        Workers.register(
            PipelineWorker::class.java,
            PipelineWorker.resolver { app?.graphOrNull()?.documentPipelineAccessor },
        )
        Workers.drain()
    }

    val trashScheduler: TrashScheduler by lazy {
        TrashScheduler(application)
    }

    /**
     * The work every process start owes (ARD 7.5).
     *
     * Three jobs, and all three are launch-safe because each is idempotent: prime the flag cache,
     * schedule the trash purge, and reconcile the file tree against the database.
     *
     * Reconciliation is the important one. A capture writes a page's original *before* its row, so a
     * process death between the two leaves a file with no row; and a crash during a delete can leave a
     * row whose folder is gone. Both are swept here rather than at the point of use, because the point
     * of use is a hot path that must not carry recovery logic.
     */
    fun prime() {
        applicationScope.launch { (flagStore as? DataStoreFlagStore)?.prime() }
        applicationScope.launch {
            // Scheduling is the app's first genuine need for background work, and it is what initialises
            // WorkManager — on demand, never at process start (ARD 12.5, 16, NFR-PERF-001). The scheduler
            // initialises internally so there is no way to enqueue work without having done so.
            runCatching { trashScheduler.schedulePeriodic() }
        }
        applicationScope.launch {
            runCatching { capturePersistence.reconcileAtStartup() }
        }
        // The camera provider is warmed in the background so the first tap on Scan finds it ready (spike S12).
        applicationScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            CameraXFacade.warm(application)
        }
    }
}
