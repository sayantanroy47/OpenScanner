// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.app.Application
import android.os.Build
import app.openscanner.app.diagnostics.AppDiagnostics
import app.openscanner.app.drag.AppDragExports
import app.openscanner.app.drag.AppDragOutSource
import app.openscanner.app.drag.DocumentDragProvider
import app.openscanner.app.drag.DragGrants
import app.openscanner.app.drag.DragOutRouter
import app.openscanner.app.evidence.AndroidEvidenceCapture
import app.openscanner.app.pdf.PdfParseService
import app.openscanner.app.pdf.RoutingPdfEngine
import app.openscanner.app.result.ScanRequestHolder
import app.openscanner.app.widget.WidgetUpdates
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.core.common.DeviceTier
import app.openscanner.core.common.DeviceTierDetector
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.TierPolicy
import app.openscanner.core.data.barcode.BarcodeHistory
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.card.CardRepository
import app.openscanner.core.data.document.DocumentFileChanges
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.form.FillProfileRepository
import app.openscanner.core.data.home.HomeTileRepository
import app.openscanner.core.data.kit.KitRepository
import app.openscanner.core.data.money.ExpenseRepository
import app.openscanner.core.data.money.FinancialReadRepository
import app.openscanner.core.data.money.WarrantyRepository
import app.openscanner.core.data.note.LinkRepository
import app.openscanner.core.data.note.NoteRepository
import app.openscanner.core.data.ocr.OcrStore
import app.openscanner.core.data.pdf.ExternalPdfRepository
import app.openscanner.core.data.pdf.PdfPasswordRepository
import app.openscanner.core.data.pdf.PdfReadingRepository
import app.openscanner.core.data.pdf.PdfViewStateRepository
import app.openscanner.core.data.people.PersonRepository
import app.openscanner.core.data.privacy.RoomEgressAuditLog
import app.openscanner.core.data.rules.RuleRepository
import app.openscanner.core.data.rules.RuleStore
import app.openscanner.core.data.send.DestinationProfileRepository
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.data.signature.SignatureRepository
import app.openscanner.core.data.storage.StorageRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.data.versions.DocumentVersions
import app.openscanner.core.data.versions.RetentionPolicy
import app.openscanner.core.data.versions.toRetentionPolicy
import app.openscanner.core.database.DatabaseFactory
import app.openscanner.core.database.OpenScannerDatabase
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.annotation.AnnotationStyleSettings
import app.openscanner.core.datastore.document.DocumentViewSettings
import app.openscanner.core.datastore.library.LibraryViewSettings
import app.openscanner.core.datastore.naming.NamingSettings
import app.openscanner.core.datastore.privacy.PrivacySettings
import app.openscanner.core.datastore.recognition.RecognitionSettings
import app.openscanner.core.datastore.security.SecuritySettings
import app.openscanner.core.datastore.signature.SignatureSettings
import app.openscanner.core.datastore.versions.VersionSettings
import app.openscanner.core.designsystem.theme.bundledBodyTypeface
import app.openscanner.core.designsystem.theme.monaSansFontBytes
import app.openscanner.core.domain.convert.AndroidFigureCropper
import app.openscanner.core.domain.convert.ArchivalImages
import app.openscanner.core.domain.convert.ComicToPdf
import app.openscanner.core.domain.convert.ConversionWorkspace
import app.openscanner.core.domain.convert.EgressWebTransport
import app.openscanner.core.domain.convert.FlowToPdf
import app.openscanner.core.domain.convert.ImagesToPdf
import app.openscanner.core.domain.convert.OfficeDocumentBuilder
import app.openscanner.core.domain.convert.PdfToImages
import app.openscanner.core.domain.convert.PdfToOffice
import app.openscanner.core.domain.convert.WebPages
import app.openscanner.core.domain.convert.XpsToPdf
import app.openscanner.core.domain.correspondent.CorrespondentRepository
import app.openscanner.core.domain.correspondent.LogoHash
import app.openscanner.core.domain.diagnostics.DiagnosticsProvider
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.document.PageOperations
import app.openscanner.core.domain.evidence.EvidenceService
import app.openscanner.core.domain.export.EvidenceZipExporter
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.Exporter
import app.openscanner.core.domain.export.ExporterRegistry
import app.openscanner.core.domain.export.JpegExporter
import app.openscanner.core.domain.export.LongImageExporter
import app.openscanner.core.domain.export.MakePdfCopy
import app.openscanner.core.domain.export.MaskingPageSource
import app.openscanner.core.domain.export.OfficeExporter
import app.openscanner.core.domain.export.PdfDocumentExporter
import app.openscanner.core.domain.export.PngExporter
import app.openscanner.core.domain.export.PresetRepository
import app.openscanner.core.domain.export.RenderedPageSource
import app.openscanner.core.domain.export.TableExporter
import app.openscanner.core.domain.export.TextExporter
import app.openscanner.core.domain.export.ZipExporter
import app.openscanner.core.domain.extract.DocumentFieldsRepository
import app.openscanner.core.domain.extract.DocumentFieldsStage
import app.openscanner.core.domain.extract.ExpiryReader
import app.openscanner.core.domain.fields.CustomFieldRepository
import app.openscanner.core.domain.filter.FilterRegistry
import app.openscanner.core.domain.idphoto.Face
import app.openscanner.core.domain.idphoto.FaceFinder
import app.openscanner.core.domain.idphoto.IdPhotoExporter
import app.openscanner.core.domain.idphoto.IdPhotoMaker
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
import app.openscanner.core.domain.importing.ImportJob
import app.openscanner.core.domain.importing.ImportScheduler
import app.openscanner.core.domain.importing.ImportStager
import app.openscanner.core.domain.importing.ImportWorker
import app.openscanner.core.domain.kit.KitExporter
import app.openscanner.core.domain.learn.ClassifierRepository
import app.openscanner.core.domain.money.MoneyActions
import app.openscanner.core.domain.naming.DocumentNamingStage
import app.openscanner.core.domain.naming.ExtractedFieldRepository
import app.openscanner.core.domain.naming.NamingPolicy
import app.openscanner.core.domain.naming.NamingTemplate
import app.openscanner.core.domain.ocr.OcrBackfill
import app.openscanner.core.domain.ocr.OcrBackfillScheduler
import app.openscanner.core.domain.ocr.OcrBackfillWorker
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.ocr.ToneReadingPicture
import app.openscanner.core.domain.ops.BlurOp
import app.openscanner.core.domain.ops.ColorDropoutOp
import app.openscanner.core.domain.ops.DewarpOp
import app.openscanner.core.domain.ops.FadedRestoreOp
import app.openscanner.core.domain.ops.FingerRemovalOp
import app.openscanner.core.domain.ops.GridRemovalOp
import app.openscanner.core.domain.ops.InpaintOp
import app.openscanner.core.domain.ops.NormalizePageOp
import app.openscanner.core.domain.ops.OpRegistry
import app.openscanner.core.domain.ops.OpStage
import app.openscanner.core.domain.ops.RecipeOpStep
import app.openscanner.core.domain.ops.StampOp
import app.openscanner.core.domain.organize.OrganizeActions
import app.openscanner.core.domain.pack.PackDownloadScheduler
import app.openscanner.core.domain.pack.PackDownloadWorker
import app.openscanner.core.domain.pdf.FormDesignActions
import app.openscanner.core.domain.pdf.GarbledPageFallback
import app.openscanner.core.domain.pdf.PdfStructureActions
import app.openscanner.core.domain.pdf.PdfToolActions
import app.openscanner.core.domain.pdf.workbench.PageRasterWriter
import app.openscanner.core.domain.pdf.workbench.PdfWorkbenchActions
import app.openscanner.core.domain.pipeline.DocumentPipeline
import app.openscanner.core.domain.pipeline.OcrPageTextStage
import app.openscanner.core.domain.pipeline.OrientationStage
import app.openscanner.core.domain.pipeline.PipelineScheduler
import app.openscanner.core.domain.pipeline.PipelineWorker
import app.openscanner.core.domain.pipeline.RenderRefreshWorker
import app.openscanner.core.domain.proactive.DueReminderWorker
import app.openscanner.core.domain.proactive.ProactiveInsights
import app.openscanner.core.domain.proactive.ProactiveStage
import app.openscanner.core.domain.proactive.ProactiveStore
import app.openscanner.core.domain.proactive.ReminderScheduler
import app.openscanner.core.domain.proactive.RoomProactiveStore
import app.openscanner.core.domain.proactive.WorkManagerReminderQueue
import app.openscanner.core.domain.quality.PageQualities
import app.openscanner.core.domain.recipe.RecipeBatchWorker
import app.openscanner.core.domain.recipe.RecipeEngine
import app.openscanner.core.domain.recipe.RecipeFilesOnDisk
import app.openscanner.core.domain.recipe.RecipeLibrary
import app.openscanner.core.domain.recipe.RecipeRunHistory
import app.openscanner.core.domain.recipe.RecipeStepExecutor
import app.openscanner.core.domain.recipe.RecipeStepRegistry
import app.openscanner.core.domain.recipe.RoomRecipeRunStore
import app.openscanner.core.domain.recipe.steps.CompressStepExecutor
import app.openscanner.core.domain.recipe.steps.MakeSearchableStepExecutor
import app.openscanner.core.domain.recipe.steps.PageNumbersStepExecutor
import app.openscanner.core.domain.recipe.steps.ProtectStepExecutor
import app.openscanner.core.domain.recipe.steps.RenameStepExecutor
import app.openscanner.core.domain.recipe.steps.WatermarkStepExecutor
import app.openscanner.core.domain.rules.DocumentFinishedHook
import app.openscanner.core.domain.rules.RepositoryRuleDocuments
import app.openscanner.core.domain.rules.RuleDocuments
import app.openscanner.core.domain.rules.RuleScheduleWorker
import app.openscanner.core.domain.search.NaturalSearch
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.domain.search.SearchReindexScheduler
import app.openscanner.core.domain.search.SearchReindexWorker
import app.openscanner.core.domain.search.SearchReindexer
import app.openscanner.core.domain.search.SemanticIndex
import app.openscanner.core.domain.search.SmartFolders
import app.openscanner.core.domain.suggest.CorrespondentSuggestions
import app.openscanner.core.domain.suggest.CustomFieldSuggestions
import app.openscanner.core.domain.suggest.DocumentText
import app.openscanner.core.domain.suggest.ExtractionSuggestions
import app.openscanner.core.domain.suggest.HeldRuleActions
import app.openscanner.core.domain.suggest.LearnedSuggestions
import app.openscanner.core.domain.suggest.SuggestionActions
import app.openscanner.core.domain.suggest.SuggestionKinds
import app.openscanner.core.domain.suggest.SuggestionRepository
import app.openscanner.core.domain.suggest.SuggestionStage
import app.openscanner.core.domain.table.DocumentTablesStage
import app.openscanner.core.domain.trash.TrashPurgeWorker
import app.openscanner.core.domain.trash.TrashScheduler
import app.openscanner.core.domain.versions.VersionSweepWorker
import app.openscanner.core.domain.work.WorkerRegistry
import app.openscanner.core.domain.work.Workers
import app.openscanner.core.enterprise.EnterprisePolicy
import app.openscanner.core.enterprise.ManagedConfigSource
import app.openscanner.core.enterprise.WorkProfile
import app.openscanner.core.evidence.AndroidEvidenceSigner
import app.openscanner.core.evidence.CounterSigner
import app.openscanner.core.evidence.EvidenceManifest
import app.openscanner.core.evidence.EvidenceSigner
import app.openscanner.core.flags.DataStoreFlagStore
import app.openscanner.core.flags.FlagStore
import app.openscanner.core.flags.createFlagStore
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.AppNavigatorImpl
import app.openscanner.core.security.EgressAuditLog
import app.openscanner.core.security.EgressClient
import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.KeystoreSecretVault
import app.openscanner.core.security.LanguagePackManager
import app.openscanner.core.security.PackInstaller
import app.openscanner.core.security.PackSideloader
import app.openscanner.core.security.PackStore
import app.openscanner.core.security.SecretVault
import app.openscanner.core.security.secrets.KeystoreSecretAead
import app.openscanner.core.security.secrets.LegacySecretSources
import app.openscanner.core.security.secrets.PinHasher
import app.openscanner.core.security.secrets.PlaintextMigration
import app.openscanner.core.security.secrets.SealedText
import app.openscanner.core.security.secrets.SecretStore
import app.openscanner.core.ui.DragOutSource
import app.openscanner.engine.barcode.BarcodeDecoder
import app.openscanner.engine.barcode.zxing.ZxingBarcodeDecoder
import app.openscanner.engine.flow.FlowTypefaces
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.engine.imaging.ImageImporter
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.LkQuadTracker
import app.openscanner.engine.imaging.PageOrientationClassifier
import app.openscanner.engine.imaging.TrackedDetector
import app.openscanner.engine.imaging.codec.AndroidImageImporter
import app.openscanner.engine.imaging.codec.JpegStreamWriter
import app.openscanner.engine.imaging.codec.NativePixelCodec
import app.openscanner.engine.imaging.ml.CornerRefinerModel
import app.openscanner.engine.imaging.ml.MlCornerRefiner
import app.openscanner.engine.imaging.ml.MlDocumentDetector
import app.openscanner.engine.imaging.ml.MlOrientationClassifier
import app.openscanner.engine.imaging.ml.PageCornerModel
import app.openscanner.engine.imaging.ml.YuNetFaceDetector
import app.openscanner.engine.imaging.ml.YuNetModel
import app.openscanner.engine.imaging.native.AndroidImageOps
import app.openscanner.engine.imaging.native.ClassicDocumentDetector
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrText
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.layout.toLayoutPage
import app.openscanner.engine.ocr.paddle.PaddleRecognizer
import app.openscanner.engine.ocr.paddle.RecModel
import app.openscanner.engine.ocr.table.Table
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PdfComposer
import app.openscanner.engine.pdf.PdfDocumentConverter
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfEmbeddedFiles
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfOverlayWriter
import app.openscanner.engine.pdf.RgbPageRasterizer
import app.openscanner.engine.pdf.edit.PdfEditEngine
import app.openscanner.engine.pdf.form.PdfFormDesignEngine
import app.openscanner.engine.pdf.isolated.IsolatedDocumentRasterizer
import app.openscanner.engine.pdf.isolated.IsolatedPdfEngine
import app.openscanner.engine.pdf.isolated.MessengerPdfWorkerLinkFactory
import app.openscanner.engine.pdf.mupdf.MuPdfComposer
import app.openscanner.engine.pdf.mupdf.MuPdfDocumentConverter
import app.openscanner.engine.pdf.mupdf.MuPdfEditEngine
import app.openscanner.engine.pdf.mupdf.MuPdfEditor
import app.openscanner.engine.pdf.mupdf.MuPdfEmbeddedFiles
import app.openscanner.engine.pdf.mupdf.MuPdfEngine
import app.openscanner.engine.pdf.mupdf.MuPdfExporter
import app.openscanner.engine.pdf.mupdf.MuPdfOverlayWriter
import app.openscanner.engine.pdf.mupdf.MuPdfReportWriter
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.feature.applock.api.AppLockConfirmation
import app.openscanner.feature.applock.impl.AppLockController
import app.openscanner.feature.applock.impl.BiometricAppLockConfirmation
import app.openscanner.feature.applock.impl.BiometricPrompting
import app.openscanner.feature.applock.impl.SystemLockClock
import app.openscanner.feature.automation.impl.AutomationSettings
import app.openscanner.feature.backup.impl.BackupWorker
import app.openscanner.feature.camera.contract.CameraLauncher
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.contract.EvidenceCapture
import app.openscanner.feature.camera.contract.TextGrabber
import app.openscanner.feature.camera.impl.CameraLauncherImpl
import app.openscanner.feature.camera.impl.facade.CameraXFacade
import app.openscanner.feature.convert.impl.ImportQueue
import app.openscanner.feature.convert.impl.PickedFiles
import app.openscanner.feature.convert.impl.SchedulerImportQueue
import app.openscanner.feature.convert.impl.StagerPickedFiles
import app.openscanner.feature.migration.impl.LibraryExportWorker
import app.openscanner.feature.migration.impl.LibraryExporter
import app.openscanner.feature.migration.impl.MigrationImportWorker
import app.openscanner.feature.migration.impl.MigrationImporter
import app.openscanner.feature.sendto.impl.UploadWorker
import app.openscanner.feature.tools.impl.RecentTools
import app.openscanner.feature.tools.impl.RepositoryToolDocuments
import app.openscanner.feature.tools.impl.SettingsRecentTools
import app.openscanner.feature.tools.impl.ToolDocuments
import app.openscanner.feature.tools.impl.ToolUsage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import app.openscanner.feature.camera.impl.R as CameraR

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
class AppContainer(
    private val application: Application,
    /**
     * The egress ledger, when the caller has one of its own. The app leaves it null and gets the Room-backed ledger;
     * a host-JVM test passes an in-memory one, because Room's bundled SQLite has no host-JVM library.
     */
    ledger: EgressAuditLog? = null,
    /**
     * The keys that sign evidence, when the caller has software ones of its own. The app leaves them null and gets the phone's
     * Keystore keys; a host-JVM test passes software keys, because the Android Keystore is not on the host JVM.
     */
    signer: EvidenceSigner? = null,
    counterSigner: CounterSigner? = null,
) {
    /** The device's tier, decided once from its memory (ARD 12.2) or as the person chose; everything that has a tier asks here. */
    val deviceTier: DeviceTier by lazy { DeviceTierDetector.detect(application) }

    /** What the tier changes: frame rate, parallel jobs, detector size, model memory, glass (M1 1.24-01). */
    val tierPolicy: TierPolicy by lazy { TierPolicy.of(deviceTier) }

    val dispatchers: AppDispatchers by lazy { DefaultAppDispatchers(maxParallelism = tierPolicy.workerParallelism) }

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
            ocrResults = database.ocrResultDao(),
            // Every version snapshot applies the person's "Keep versions" choice, read when the snapshot is made (FR-LIB-012).
            retentionPolicy = { versionSettings.get().toRetentionPolicy() },
        )
    }

    /** The folder tree (M2 2.1, FR-LIB-002). Shares the document DAO, which clears `folderId` when a folder goes. */
    val folderRepository: FolderRepository by lazy {
        FolderRepository(folders = database.folderDao(), documents = database.documentDao(), dispatchers = dispatchers)
    }

    /** Tags and the documents that carry them (M2 2.1, FR-LIB-002). */
    val tagRepository: TagRepository by lazy {
        TagRepository(tags = database.tagDao(), dispatchers = dispatchers)
    }

    /** The expense ledger, the warranties and what was read from financial paper (M2 6.2, FR-AI-008 to FR-AI-013). */
    val expenseRepository: ExpenseRepository by lazy {
        ExpenseRepository(expenses = database.expenseDao(), dispatchers = dispatchers)
    }

    val warrantyRepository: WarrantyRepository by lazy {
        WarrantyRepository(warranties = database.warrantyDao(), dispatchers = dispatchers)
    }

    val financialReadRepository: FinancialReadRepository by lazy {
        FinancialReadRepository(reads = database.financialReadDao(), dispatchers = dispatchers)
    }

    /** The files a PDF carries, read by MuPDF: how an e-invoice inside a PDF is found (M2 6.2, FR-CNV-015). */
    val pdfEmbeddedFiles: PdfEmbeddedFiles by lazy { MuPdfEmbeddedFiles(dispatchers) }

    /** The money use cases: reading receipts and e-invoices, and writing reports and claim packs (M2 6.2). */
    val moneyActions: MoneyActions by lazy {
        MoneyActions(
            documents = documentRepository,
            ocr = ocrJob,
            reads = financialReadRepository,
            exports = exportDocument,
            pdfWriter = MuPdfReportWriter(pdfExporter, dispatchers),
            embeddedFiles = pdfEmbeddedFiles,
            fileStore = fileStore,
            dispatchers = dispatchers,
        )
    }

    /** Notes and voice notes on a document (M2 6.6, FR-LIB-014). */
    val noteRepository: NoteRepository by lazy {
        NoteRepository(notes = database.noteDao(), fileStore = fileStore, dispatchers = dispatchers)
    }

    /** Documents linked to one another (M2 6.6, FR-LIB-014). */
    val linkRepository: LinkRepository by lazy {
        LinkRepository(links = database.linkDao(), documents = database.documentDao(), dispatchers = dispatchers)
    }

    /** People, pets, vehicles and homes, and their documents (M2 6.6, FR-LIB-015). */
    val personRepository: PersonRepository by lazy {
        PersonRepository(people = database.personDao(), documents = database.documentDao(), dispatchers = dispatchers)
    }

    /** The IDs & Cards shelf and the sensitive flag (M2 6.6, FR-LIB-016). */
    val cardRepository: CardRepository by lazy {
        CardRepository(cards = database.cardDao(), dispatchers = dispatchers)
    }

    /** Application kits and their checklists (M2 6.6, FR-LIB-017). */
    val kitRepository: KitRepository by lazy {
        KitRepository(kits = database.kitDao(), documents = database.documentDao(), dispatchers = dispatchers)
    }

    /** The tiles pinned to Home (M2 6.6, FR-UX-013). */
    val homeTileRepository: HomeTileRepository by lazy {
        HomeTileRepository(tiles = database.homeTileDao(), dispatchers = dispatchers)
    }

    /** The storage manager's numbers and clean-up (M2 6.6, FR-LIB-013). */
    val storageRepository: StorageRepository by lazy {
        StorageRepository(fileStore = fileStore, documents = documentRepository, dispatchers = dispatchers)
    }

    /** The expiry a person's document may be suggested, from its own text and dates (M2 6.6, FR-LIB-015). Never sets one. */
    val expiryReader: ExpiryReader by lazy {
        ExpiryReader(
            documents = documentRepository,
            fileStore = fileStore,
            extracted = extractedFieldRepository,
            dispatchers = dispatchers,
        )
    }

    /** An application kit exported as one ordered PDF, or as a ZIP of fitted PDFs (M2 6.6, FR-LIB-017). */
    val kitExporter: KitExporter by lazy {
        KitExporter(
            kits = kitRepository,
            documents = documentRepository,
            exports = exportDocument,
            fileStore = fileStore,
            editor = pdfEditor,
            dispatchers = dispatchers,
        )
    }

    /** The inbox of proposals and the history of AI changes (M6 6.1-01, 6.1-02). */
    val suggestionRepository: SuggestionRepository by lazy {
        SuggestionRepository(
            suggestions = database.suggestionDao(),
            history = database.aiChangeDao(),
            dispatchers = dispatchers,
            // The managed "Turn off on-device AI" setting (A11d-026): read on every call, so a policy change applies at once.
            aiAllowed = { enterprisePolicy.value.aiAllowed },
        )
    }

    /** The personal classifier's examples, which it learns from each filing (M6 6.1-03, FR-AI-005). */
    val classifierRepository: ClassifierRepository by lazy {
        ClassifierRepository(dao = database.classifierDao(), dispatchers = dispatchers)
    }

    /** Correspondents, matched by name, IBAN and tax ID (M6 6.1-04, FR-AI-006). */
    val correspondentRepository: CorrespondentRepository by lazy {
        CorrespondentRepository(dao = database.correspondentDao(), dispatchers = dispatchers)
    }

    /** Custom typed fields per document type, and their values (M6 6.1-05, FR-AI-007). */
    val customFieldRepository: CustomFieldRepository by lazy {
        CustomFieldRepository(dao = database.customFieldDao(), dispatchers = dispatchers)
    }

    /** The recognised text of a document, page by page, for the suggestion stages and the inbox. */
    val documentText: DocumentText by lazy { DocumentText(documents = documentRepository, ocr = ocrJob) }

    /**
     * The rules engine's held matches, applied or dismissed from the inbox (M6 6.5 integration). The engine is the graph's, so the
     * one instance whose lock keeps events from interleaving does the work; while the graph is not built, both answer false.
     */
    val heldRules: HeldRuleActions = object : HeldRuleActions {
        override suspend fun apply(entryId: Long): Boolean =
            (application as? OpenScannerApplication)?.graphOrNull()?.ruleEngineAccessor?.applyHeld(entryId) != null

        override suspend fun dismiss(entryId: Long): Boolean =
            (application as? OpenScannerApplication)?.graphOrNull()?.ruleEngineAccessor?.dismissHeld(entryId) == true
    }

    /** What the inbox does with a suggestion: applies, records, undoes and learns (M6 6.1-01..03). */
    val suggestionActions: SuggestionActions by lazy {
        SuggestionActions(
            store = suggestionRepository,
            documents = documentRepository,
            tags = tagRepository,
            folders = folderRepository,
            correspondents = correspondentRepository,
            fields = customFieldRepository,
            classifier = classifierRepository,
            extracted = extractedFieldRepository,
            text = documentText,
            held = heldRules,
        )
    }

    /**
     * The name a learned label is shown by: a folder's or a tag's name, a correspondent's name, or the document type's id, which is
     * what the type is called in the database.
     */
    private suspend fun learnedLabelName(kind: String, label: String): String? = when (kind) {
        SuggestionKinds.FOLDER -> folderRepository.folder(FolderId(label))?.name
        SuggestionKinds.TAG -> tagRepository.observeAll().first().firstOrNull { it.id.value == label }?.name
        SuggestionKinds.CORRESPONDENT -> correspondentRepository.byId(label)?.name
        else -> label
    }

    /**
     * The letterhead hash of a document's first page, read from its original picture (M6 6.1-04, FR-AI-006). The page is decoded and
     * scaled by the imaging engine. Null when the document has no pages or the picture cannot be read.
     */
    private suspend fun letterheadHashOf(documentId: DocumentId): Long? {
        val first = documentRepository.pages(documentId).minByOrNull { it.index } ?: return null
        val jpeg = runCatching { java.io.File(first.originalPath).readBytes() }.getOrNull() ?: return null
        return LogoHash.ofFirstPage(jpeg, imageOps, NativePixelCodec)
    }

    /**
     * Every suggestion source this build has (M6 6.1-01, ADR-0014). A new kind of suggestion is a new source in this list.
     */
    val suggestionStage: SuggestionStage by lazy {
        SuggestionStage(
            documents = documentRepository,
            text = documentText,
            extracted = extractedFieldRepository,
            store = suggestionRepository,
            actions = suggestionActions,
            correspondents = correspondentRepository,
            tags = tagRepository,
            sources = listOf(
                ExtractionSuggestions(),
                CorrespondentSuggestions(correspondents = correspondentRepository),
                LearnedSuggestions(classifier = classifierRepository, nameOf = ::learnedLabelName),
                CustomFieldSuggestions(fields = customFieldRepository),
            ),
            letterhead = ::letterheadHashOf,
            aiAllowed = { enterprisePolicy.value.aiAllowed },
        )
    }

    /** The organising use cases, with the undo of each (M2 2.1, FR-LIB-004). */
    val organizeActions: OrganizeActions by lazy {
        OrganizeActions(
            documents = documentRepository,
            folders = folderRepository,
            tags = tagRepository,
            exports = exportDocument,
            dispatchers = dispatchers,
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
                    installed = ::installedRecognitionModels,
                    maxEdgePx = tierPolicy.recognitionMaxEdgePx,
                    detectorLongSide = tierPolicy.textDetectionLongSide,
                    detectorRunPixels = tierPolicy.textDetectionRunPixels,
                    recognitionBatch = tierPolicy.recognitionBatchSize,
                ),
            ),
        )
    }

    /**
     * The text-recognition settings as the store holds them, kept current for the readers that run for every page and so
     * cannot wait for the store. Starts from the defaults, which are what the store holds until it has been read.
     */
    private val recognitionNow: StateFlow<RecognitionSettings> by lazy {
        settingsStoreFactory
            .create("recognition", RecognitionSettings.serializer(), RecognitionSettings.Default)
            .flow
            .stateIn(applicationScope, SharingStarted.Eagerly, RecognitionSettings.Default)
    }

    /** Whether text recognition is switched on, read from the store for each page so that turning it off stops the next one. */
    private suspend fun recognitionEnabled(): Boolean = settingsStoreFactory
        .create("recognition", RecognitionSettings.serializer(), RecognitionSettings.Default)
        .get()
        .enabled

    /**
     * The languages text is read in, most preferred first: the ones the person chose in Settings, or else the phone's own,
     * then English as the Latin-script fallback. The recogniser takes the first it can read; the packs of task 1.9 widen
     * what it can, and a smarter choice (from what the page itself looks like) comes with them.
     */
    private fun recognitionLanguages(): List<String> {
        val chosen = recognitionNow.value.languageTags
        if (chosen.isNotEmpty()) return chosen
        val locales = application.resources.configuration.locales
        return languagePacks.registry.value.defaultFor((0 until locales.size()).map { locales[it].toLanguageTag() })
    }

    /** The language packs on the device, as recognition models (M1 1.9-09); asked afresh for every page. */
    private fun installedRecognitionModels(): List<RecModel> = languagePacks.registry.value.usable()
        .filter { !it.bundled }
        .mapNotNull { pack ->
            val hash = packStore.modelSha256(pack.id) ?: return@mapNotNull null
            RecModel(
                id = pack.id,
                languages = pack.languageTags.toSet(),
                // The hash is part of the id: the runtime caches sessions by id, and a pack replaced under the same id must open its
                // new network rather than the one already loaded.
                spec = ModelSpec(id = "pack-${pack.id}-$hash", sha256 = hash),
                readModel = { packStore.modelFile(pack.id).readBytes() },
                readDictionary = {
                    packStore.dictionaryFile(pack.id).readText(Charsets.UTF_8).lines().filter { it.isNotEmpty() }
                },
            )
        }

    /** Records a page's text and indexes it for search (M1 1.8-05, 1.8-08). */
    val ocrStore: OcrStore by lazy {
        OcrStore(
            results = database.ocrResultDao(),
            search = database.searchDao(),
            pages = database.pageDao(),
            documents = database.documentDao(),
            dispatchers = dispatchers,
            onIndexed = { pageId, documentId, text -> semanticIndex.indexPage(pageId, documentId, text) },
        )
    }

    /** Text grab's reader: the same recogniser over one still, keeping nothing (M1 1.15-01). */
    val textGrabber: TextGrabber by lazy {
        RecognizerTextGrabber(recognizerRegistry, ::recognitionLanguages, dispatchers, enabled = ::recognitionEnabled)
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
            enabled = ::recognitionEnabled,
            // A Black & White page is read from its tone picture, not its threshold (R4 OCRSRC).
            readingPicture = ToneReadingPicture(renderPipeline),
        )
    }

    /** Moves pages between documents, merges documents and stitches pieces of a long page, each with an undo (M1 1.18). */
    val pageMoves: PageMoves by lazy {
        // The pieces of a stitch or a glare fusion are rendered from the page's current recipe, not read from a render made before the
        // latest edit.
        PageMoves(
            repository = documentRepository,
            processing = pipelineScheduler,
            codec = NativePixelCodec,
            textOf = { ocrJob.readRecorded(it) },
            renderer = pageRenderer,
            // The Trash holds the pieces until the purge, so Undo can put them back. The Trash lives in the graph, which exists
            // by the time a page move is first asked for.
            trash = (application as? OpenScannerApplication)?.graphOrNull()?.trashRepositoryAccessor,
            pieceTitleTemplate = application.getString(CameraR.string.os_feature_camera_impl_trash_page_title),
            dispatchers = dispatchers,
        )
    }

    /** The passport and ID photo maker: a page to a file a portal accepts, a print sheet and a library document (M1 1.20). */
    val idPhotoMaker: IdPhotoMaker by lazy {
        IdPhotoMaker(
            repository = documentRepository,
            renderer = pageRenderer,
            codec = NativePixelCodec,
            exporter = IdPhotoExporter(NativePixelCodec, dispatchers),
            fileStore = fileStore,
            dispatchers = dispatchers,
            processing = pipelineScheduler,
            faceFinder = FaceFinder { picture ->
                faceDetector.detect(picture)?.map { f ->
                    Face(f.left, f.top, f.right, f.bottom, f.leftEyeX, f.leftEyeY, f.rightEyeX, f.rightEyeY)
                }
            },
        )
    }

    /** The ID photo maker's face detector (YuNet, docs/models.md); one instance so its model session is reused. */
    private val faceDetector: YuNetFaceDetector by lazy {
        YuNetFaceDetector(ortRuntime, { application.assets.open(YuNetModel.ASSET_PATH).use { it.readBytes() } })
    }

    val documentActions: DocumentActions by lazy {
        DocumentActions(
            repository = documentRepository,
            dispatchers = dispatchers,
            processing = pipelineScheduler,
            scanTitle = application.getString(R.string.document_scan_title),
            trash = { (application as? OpenScannerApplication)?.graphOrNull()?.trashRepositoryAccessor },
        )
    }

    /** The PDF editor on MuPDF (phase 3.5): the one engine every PDF tool writes through. */
    val pdfEditor: PdfEditor by lazy { MuPdfEditor(dispatchers) }

    /**
     * The PDF tools (phase 3.5). Writes are staged in the app's cache, where a size prediction also measures its scratch files,
     * and then adopted by the library, so an interrupted tool leaves nothing in the library.
     */
    val pdfToolActions: PdfToolActions by lazy {
        PdfToolActions(
            documentRepository,
            pdfEditor,
            dispatchers,
            File(application.cacheDir, "pdf-work"),
            documentVersions,
        )
    }

    /** The one versioning service (phase 5.5, FR-LIB-012), owned by the document repository so every snapshot goes through it. */
    val documentVersions: DocumentVersions by lazy { documentRepository.documentVersions }

    /** The recipe steps the app builds in (phase 5.5, FR-WFL-003). Features contribute theirs through the graph's registry. */
    val builtinRecipeSteps: List<RecipeStepExecutor> by lazy {
        listOf(
            CompressStepExecutor(pdfEditor),
            RenameStepExecutor(),
            ProtectStepExecutor(pdfEditor),
            MakeSearchableStepExecutor(pdfStructureActions),
            PageNumbersStepExecutor(pdfEditor) { monaSansFontBytes(application) },
            WatermarkStepExecutor(pdfEditor) { monaSansFontBytes(application) },
        )
    }

    /** Saved recipes: the list, the editor's save, delete, and JSON import and export (phase 5.5). */
    fun newRecipeLibrary(registry: RecipeStepRegistry): RecipeLibrary = RecipeLibrary(ruleRepository, registry)

    /** The runs as the recipe list and the run screen show them, read from the run tables (phase 5.5). */
    fun newRecipeRunHistory(registry: RecipeStepRegistry): RecipeRunHistory = RecipeRunHistory(database.recipeDao(), registry)

    /** Runs recipes over batches of PDFs, with each run's progress kept in the database so a killed run resumes (phase 5.5). */
    fun newRecipeEngine(registry: RecipeStepRegistry): RecipeEngine = RecipeEngine(
        registry = registry,
        store = RoomRecipeRunStore(database.recipeDao(), dispatchers),
        files = RecipeFilesOnDisk(documentRepository, pdfEditor, File(application.cacheDir, "recipe-work")),
        library = ruleDocuments,
        sources = runSourcePdfs,
    )

    /** The PDF composer on MuPDF (phase 5.1): the engine the page workbench draws its pages through. */
    val pdfComposer: PdfComposer by lazy { MuPdfComposer(dispatchers) }

    /**
     * The page workbench (phase 5.1). It shares the tool scratch area with the page tools, and adopts a result only when it is whole.
     */
    val pdfWorkbenchActions: PdfWorkbenchActions by lazy {
        PdfWorkbenchActions(
            repository = documentRepository,
            editor = pdfEditor,
            composer = pdfComposer,
            raster = PageRasterWriter(
                rasterizer = documentRasterizer,
                exporter = pdfExporter,
                straighten = PageRasterWriter.straightenerOf(imageOps),
                pixels = NativePixelCodec,
                barcodes = barcodeDecoder,
                recognizer = { recognizerRegistry.active() },
                languages = ::recognitionLanguages,
                dispatchers = dispatchers,
                scratch = File(application.cacheDir, "pdf-work"),
            ),
            dispatchers = dispatchers,
            scratchDirectory = File(application.cacheDir, "pdf-work"),
        )
    }

    /** The engine the form designer opens documents with (M4 4.2): MuPDF, as the viewer reads them. */
    val pdfFormDesignEngine: PdfFormDesignEngine by lazy { MuPdfEngine(dispatchers) }

    /** The form designer's document operations (M4 4.2). Saves go through the library's snapshot, as the page tools' do. */
    val formDesignActions: FormDesignActions by lazy {
        FormDesignActions(documentRepository, pdfFormDesignEngine, dispatchers)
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
            // A page the orientation model left turned reads clearly better the right way up: the recogniser turns it once,
            // never over a person's own turn, and the pipeline renders and reads it again (A3-003, round 3).
            text = OcrPageTextStage(
                job = ocrJob,
                onTurned = { page, clockwise -> pageOperations.turnUprightForText(page.id, clockwise) },
            ),
            fields = documentFieldsStage,
            naming = documentNamingStage,
            suggestions = suggestionStage,
            tables = documentTablesStage,
            evidence = evidenceService,
            pagesAtOnce = tierPolicy.pagesAtOnce,
            // The rules run once a document is whole. The engine is reached through the graph, which is built from this container,
            // so the hook asks for it when a document finishes rather than at construction (M6 6.5, FR-WFL-001).
            finished = DocumentFinishedHook { id ->
                val graph = (application as? OpenScannerApplication)?.graphOrNull()
                graph?.ruleEngineAccessor?.documentFinished(id)
                // The automation API's "OCR done" event (M7 7.5): the pipeline has read every page's text.
                graph?.automationService?.ocrDone(id)
            },
            proactive = proactiveStage,
        )
    }

    /** The due dates, page fingerprints, reference numbers and links kept per document (M6 6.3, FR-AI-011, 015, 016). */
    val proactiveStore: ProactiveStore by lazy { RoomProactiveStore(database.proactiveDao(), dispatchers) }

    /**
     * The read side of the proactive features: the duplicates, the documents that are "See also", and the link chains. "See also"
     * by similar words asks the full-text index, so it costs a search and not a scan of the library.
     */
    val proactiveInsights: ProactiveInsights by lazy {
        ProactiveInsights(proactiveStore, dispatchers) { words ->
            // Fifty hits is enough to rank a "See also" list of five; the search is asked for the words, not for the library.
            val hits = searchProvider.search(words, limit = 50).getOrNull().orEmpty()
            // The index keeps the words of a document that went to Trash, so each hit is asked whether it is still live (R09a-011).
            liveDocumentIds(hits.map { it.documentId }) { id -> documentRepository.document(id)?.isTrashed == false }
        }
    }

    /**
     * Reads the due dates, fingerprints and reference numbers of a document at the end of its pipeline (M6 6.3). Each page is
     * looked at through its thumbnail, which is small enough to decode for a hash and a blank check; it is a WebP, so it is read
     * by [PagePixels] and not by the JPEG codec.
     */
    val proactiveStage: ProactiveStage by lazy {
        ProactiveStage(
            pagesOf = { documentRepository.pages(it) },
            textOf = { ocrJob.readRecorded(it) },
            imageOf = { page ->
                val path = page.thumbPath ?: page.renderPath ?: page.originalPath
                withContext(dispatchers.io) {
                    runCatching { PagePixels.decode(File(path)) }.getOrNull()
                }
            },
            store = proactiveStore,
        )
    }

    /** Sets and takes back due-date reminders; the only place a reminder is ever queued (M6 6.3, NFR-AI-003). */
    val reminderScheduler: ReminderScheduler by lazy {
        ReminderScheduler(proactiveStore, WorkManagerReminderQueue(application))
    }

    /** What the diagnostics screen reports (M1 1.25-02). */
    val diagnostics: DiagnosticsProvider by lazy { AppDiagnostics(this, application) }

    /** The key that signs evidence, kept in the phone's Keystore and unable to leave it (M1 1.23-01). */
    val evidenceSigner: AndroidEvidenceSigner by lazy { AndroidEvidenceSigner() }

    /** Seals, keeps and checks the evidence records of documents made in Evidence mode (M1 1.23). */
    val evidenceService: EvidenceService by lazy {
        EvidenceService(
            documents = documentRepository,
            fileStore = fileStore,
            signer = signer ?: evidenceSigner,
            app = {
                EvidenceManifest.AppInfo("OpenScanner", BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong())
            },
            device = { EvidenceManifest.DeviceInfo(Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT) },
            dispatchers = dispatchers,
            counterSigner = counterSigner ?: app.openscanner.core.evidence.AndroidCounterSigner(application),
        )
    }

    /** Where the phone is, for Evidence mode only (M1 1.23-02). */
    val evidenceCapture: EvidenceCapture by lazy { AndroidEvidenceCapture(application, evidenceService, dispatchers) }

    /** What was read off a card or a passport, kept with its document (M1 1.14-03). */
    val documentFieldsRepository: DocumentFieldsRepository by lazy {
        DocumentFieldsRepository(database.documentFieldsDao(), dispatchers)
    }

    /** Reads those fields from the recognised text, at the end of the pipeline (M1 1.14). */
    val documentFieldsStage: DocumentFieldsStage by lazy {
        DocumentFieldsStage(documentRepository, ocrJob, documentFieldsRepository)
    }

    /** The naming choice the person made in Settings: whether documents are named, and the template (FR-AI-003). */
    val namingSettings: TypedSettingsStore<NamingSettings> by lazy {
        settingsStoreFactory.create("naming", NamingSettings.serializer(), NamingSettings.Default)
    }

    /** The date, issuer and title read from each document's text, with their sources (FR-AI-004, M1 2.3-02). */
    val extractedFieldRepository: ExtractedFieldRepository by lazy {
        ExtractedFieldRepository(database.extractedFieldDao(), dispatchers)
    }

    /** The automation rules and their log (M6 6.5, FR-WFL-001, schema 14). */
    val ruleRepository: RuleStore by lazy {
        RuleRepository(database.automationDao(), database.ruleLogDao(), dispatchers)
    }

    /** The documents as the rules read and change them (FR-WFL-001). */
    val ruleDocuments: RuleDocuments by lazy {
        RepositoryRuleDocuments(documentRepository, tagRepository, folderRepository, extractedFieldRepository, ocrJob)
    }

    /** Reads those values and names each saved document from them, at the end of the pipeline (M1 2.3-03). */
    val documentNamingStage: DocumentNamingStage by lazy {
        DocumentNamingStage(
            documents = documentRepository,
            ocr = ocrJob,
            fields = extractedFieldRepository,
            policy = {
                val settings = namingSettings.get()
                NamingPolicy(
                    enabled = settings.enabled,
                    template = settings.template?.takeIf { it.isNotBlank() } ?: NamingTemplate.DEFAULT,
                )
            },
            suggestions = suggestionRepository,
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
        CapturePersistence(
            documentRepository,
            fileStore,
            dispatchers,
            onFinished = { id ->
                // The automation API's "scan finished" event (M7 7.5); nothing is sent unless the person turned automation on.
                (application as? OpenScannerApplication)?.graphOrNull()?.automationService?.scanFinished(id, created = true)
            },
            // The pages in Trash keep their folders through the startup sweep of orphan page folders. With no graph yet the read
            // throws, so that sweep is skipped for this run rather than taking a trashed page's folder for an orphan.
            trashedPageIds = {
                val trash = (application as? OpenScannerApplication)?.graphOrNull()?.trashRepositoryAccessor
                    ?: error("Trash is not ready")
                trash.itemsOf(TrashKinds.PAGE).map { it.ownerRef }.toSet()
            },
        )
    }

    /** Every capture mode this build ships (ADR-0014). */
    val captureModes: CaptureModeRegistry by lazy {
        app.openscanner.app.shell.captureModeRegistry()
    }

    /**
     * The PDF engine. Phase 4 wires the in-tree writer; Phase 13 swaps in the MuPDF-backed one
     * (ADR-0002), and this is the single line that changes.
     */
    val pdfExporter: PdfExporter by lazy { MuPdfExporter(dispatchers) }

    /** Every export format this build can produce (ADR-0014). */
    val exporters: ExporterRegistry by lazy {
        ExporterRegistry(
            listOf(
                PdfDocumentExporter(
                    pdfExporter,
                    dispatchers,
                    // The page list is read once per export, not once a page.
                    textsOf = { document ->
                        val pages = documentRepository.pages(document.id)
                        val read: suspend (Int) -> OcrPageResult? = { index ->
                            pages.getOrNull(index)?.let { ocrJob.readRecorded(it) }
                        }
                        read
                    },
                    // A sealed evidence document's PDF carries its record, so the file alone can be checked (M1 1.23-03).
                    attachmentsOf = { document ->
                        evidenceService.bundleOf(document.id)?.files().orEmpty().map { (path, bytes) ->
                            val name = path.substringAfterLast('/')
                            val type = if (name.endsWith(".json")) "application/json" else "text/plain"
                            app.openscanner.engine.pdf.PdfAttachment(name, type, bytes)
                        }
                    },
                ),
                JpegExporter(dispatchers),
                PngExporter(dispatchers),
                ZipExporter(dispatchers),
                // Stitched in bands by the native encoder, so a long document is not limited by one bitmap (M1 1.11-12).
                LongImageExporter(dispatchers) { file, width, height, quality ->
                    val stream = JpegStreamWriter.open(file, width, height, quality)
                    stream?.let { writer ->
                        object : app.openscanner.core.domain.export.BandWriter {
                            override fun write(rgb: ByteArray, rows: Int) = writer.write(rgb, rows)

                            override fun finish() = writer.finish()

                            override fun close() = writer.close()
                        }
                    }
                },
                TextExporter(dispatchers) { document, index ->
                    documentRepository.pages(document.id).getOrNull(index)?.let { ocrJob.textOf(it) }
                },
                // Tables as a workbook and as CSV: the cells as the person last saw them (M1 1.22-03).
                TableExporter(ExportFormat.XLSX, dispatchers, tablesOf = ::tablesOfPage),
                TableExporter(ExportFormat.CSV, dispatchers, tablesOf = ::tablesOfPage),
                // The originals and their signed record, for anyone to check (M1 1.23-03).
                EvidenceZipExporter(evidenceService, dispatchers),
            ) + officeExporters(),
        )
    }

    /**
     * A library document as a Word, PowerPoint, HTML, Markdown, JSON or EPUB file (M5 5.3, FR-CNV-006, 008, 009, 010). The text is what
     * the pipeline recognised on each page, laid out by the same analyser for every format.
     */
    private fun officeExporters(): List<Exporter> = ExportFormat.entries.filter { it.isOffice }.map { format ->
        OfficeExporter(format, dispatchers, officeDocumentBuilder) { document, index ->
            documentRepository.pages(document.id).getOrNull(index)?.let { ocrJob.readRecorded(it) }?.toLayoutPage()
        }
    }

    /** The one builder every office document is made with: its figures are cut from page pictures on the platform codec (M5 5.3). */
    val officeDocumentBuilder: OfficeDocumentBuilder by lazy { OfficeDocumentBuilder(AndroidFigureCropper()) }

    /** A PDF's pages as a Word, PowerPoint, HTML, Markdown, JSON or EPUB file (M5 5.3, FR-CNV-006, 008, 009, 010). */
    val pdfToOffice: PdfToOffice by lazy {
        PdfToOffice(documentRasterizer, isolatedPdfEngine, officeDocumentBuilder, recognizerRegistry, dispatchers)
    }

    private suspend fun tablesOfPage(document: Document, index: Int): List<Table> =
        documentRepository.pages(document.id).getOrNull(index)
            ?.let { documentTablesStage.tablesOf(it)?.tables }
            .orEmpty()

    /** Finds the rows and columns of a table page and keeps them with it (M1 1.22). */
    val documentTablesStage: DocumentTablesStage by lazy {
        DocumentTablesStage(documentRepository, ocrJob, fileStore, NativePixelCodec, dispatchers)
    }

    /** Picture files in as upright JPEGs (M1 1.12-03). */
    val imageImporter: ImageImporter by lazy { AndroidImageImporter(dispatchers) }

    /**
     * PDFs from outside the app, read in the isolated parser process (phase 4.5, FR-SEC-013). The external-open path of the viewer (3.2)
     * reads through this via [pdfEngine]'s routing, and the drag-and-drop import through [documentRasterizer]. Library documents keep the
     * in-process engine.
     */
    val isolatedPdfEngine: IsolatedPdfEngine by lazy {
        IsolatedPdfEngine(
            MessengerPdfWorkerLinkFactory(
                application,
                android.content.ComponentName(application, PdfParseService::class.java),
            ),
        )
    }

    /**
     * The grants that let another app read one dragged document or page (FR-UX-014). Shared by the issuer that starts a drag and the
     * provider that serves it, so a token issued by one is redeemed by the other.
     */
    val dragGrants: DragGrants by lazy { DragGrants() }

    /** Serves a dragged document or page to the app it was dropped on: the export happens here, when that app opens it. */
    val dragOutRouter: DragOutRouter by lazy {
        DragOutRouter(dragGrants, AppDragExports(documentRepository, fileStore, exportDocument))
    }

    /** Issues the content URIs a drag carries out of the app (FR-UX-014). */
    val dragOutSource: DragOutSource by lazy {
        AppDragOutSource(dragGrants, application.packageName + DocumentDragProvider.AUTHORITY_SUFFIX)
    }

    /**
     * The pages of a PDF or a TIFF, drawn as pictures (M1 1.12-04). A PDF is parsed in the isolated process, because an import is
     * where a file from outside first meets the app (FR-SEC-013).
     */
    val documentRasterizer: DocumentRasterizer by lazy { IsolatedDocumentRasterizer(isolatedPdfEngine) }

    /** Opens PDF documents for the viewer: one actor per open document (M3 3.1, ARD §10). */
    val pdfEngine: PdfEngine by lazy {
        RoutingPdfEngine(library = MuPdfEngine(dispatchers), external = isolatedPdfEngine)
    }

    /** Opens PDF documents for editing: the text layer, the bookmarks and the page labels, saved incrementally (M3 5.2). */
    val pdfEditEngine: PdfEditEngine by lazy { MuPdfEditEngine(dispatchers) }

    /** The OCR text of a PDF page whose own text is unusable, for the viewer's search, selection and copy (M3 5.2, FR-OCR-008). */
    val garbledPageFallback: GarbledPageFallback by lazy {
        GarbledPageFallback(dispatchers, documentRasterizer, recognizerRegistry)
    }

    /** The PDF structure use cases: make searchable, bookmarks from headings, and the outline and page-label editors (M3 5.2). */
    val pdfStructureActions: PdfStructureActions by lazy {
        PdfStructureActions(dispatchers, pdfEngine, pdfEditEngine, documentRasterizer, pdfExporter, recognizerRegistry)
    }

    /** The view mode each PDF document was last shown in (M3 3.1, FR-VWR-002). */
    val pdfViewStateRepository: PdfViewStateRepository by lazy {
        PdfViewStateRepository(database.pdfViewStateDao(), dispatchers)
    }

    /** The signature library and the placements waiting for finalising (M3 3.4, FR-SIG-002 and FR-SIG-004). */
    val signatureRepository: SignatureRepository by lazy {
        SignatureRepository(database.signatureDao(), secretStore, dispatchers)
    }

    /** Writes placed signatures into a PDF (M3 3.4, FR-SIG-004): an incremental save on a copy, replacing the original last. */
    val pdfOverlayWriter: PdfOverlayWriter by lazy { MuPdfOverlayWriter(dispatchers) }

    /** The signature library's switches: the optional confirmation before use, and the date-stamp format (FR-SIG-002, FR-SIG-003). */
    val signatureSettings: TypedSettingsStore<SignatureSettings> by lazy {
        settingsStoreFactory.create(SignatureSettings.STORE, SignatureSettings.serializer(), SignatureSettings.Default)
    }

    /** Tells the open viewers that a document's file was written over (M3 3.4, FR-SIG-004). */
    val documentFileChanges: DocumentFileChanges by lazy { DocumentFileChanges() }

    /**
     * The app lock's confirmation, asked with the lock's own biometric prompt before a signature is used (M3 3.4, FR-SIG-002). Available
     * only while the lock is set and a strong biometric is usable.
     */
    val appLockConfirmation: AppLockConfirmation by lazy {
        BiometricAppLockConfirmation(
            lockEnabled = { appLockController.securitySettings.value.lockEnabled },
            biometricAvailable = { BiometricPrompting.canUse(application) },
        )
    }

    /** Where each PDF was read, its colours and its keep-awake switch (M3 3.2, FR-VWR-006). */
    val pdfReadingRepository: PdfReadingRepository by lazy {
        PdfReadingRepository(database.pdfReadingStateDao(), dispatchers)
    }

    /** The PDFs other apps shared with OpenScanner, most recent first (M3 3.2, FR-VWR-008). */
    val externalPdfRepository: ExternalPdfRepository by lazy {
        ExternalPdfRepository(database.externalPdfDao(), dispatchers)
    }

    /** The encrypted "My Profile" and the values typed into form fields before (M4 4.1, FR-FRM-005), sealed in the secret store. */
    val fillProfileRepository: FillProfileRepository by lazy {
        FillProfileRepository(secretStore)
    }

    /** The passwords the person chose to remember for protected PDFs, sealed in the secret store (M3 3.2, FR-VWR-007). */
    val pdfPasswordRepository: PdfPasswordRepository by lazy {
        PdfPasswordRepository(secretStore)
    }

    /** The request the scan-for-result activity is serving, for the screens it shows (M1 1.13-05). */
    val scanRequests: ScanRequestHolder = ScanRequestHolder()

    /** Copies what the person chose into the app, so an import does not depend on a grant that is about to lapse. */
    val importStager: ImportStager by lazy {
        ImportStager(application.contentResolver, File(application.filesDir, "imports"), dispatchers)
    }

    val importScheduler: ImportScheduler by lazy { ImportScheduler(application) }

    /** Copies the pictures or PDF a conversion tool was given into the app, as the import does (FR-CNV-001, FR-CNV-002). */
    val pickedFiles: PickedFiles by lazy { StagerPickedFiles(importStager) }

    /** PDF to document's remembered "check scanned text" choice (C4), in its own settings file. */
    val scannedTextChecks: app.openscanner.feature.convert.impl.ScannedTextChecks by lazy {
        val store = settingsStoreFactory.create(
            app.openscanner.core.datastore.convert.ConvertSettings.STORE,
            app.openscanner.core.datastore.convert.ConvertSettings.serializer(),
            app.openscanner.core.datastore.convert.ConvertSettings.Default,
        )
        object : app.openscanner.feature.convert.impl.ScannedTextChecks {
            override suspend fun wanted(): Boolean = store.get().checkScannedText

            override suspend fun setWanted(wanted: Boolean): Boolean = store.tryUpdate { it.copy(checkScannedText = wanted) }
        }
    }

    /** Queues the import that adds a converted PDF to the library (FR-CNV-001). */
    val importQueue: ImportQueue by lazy { SchedulerImportQueue(importScheduler) }

    /** Pictures to a PDF (FR-CNV-001). */
    val imagesToPdf: ImagesToPdf by lazy { ImagesToPdf(imageImporter, pdfExporter, dispatchers) }

    /** A PDF's pages to pictures (FR-CNV-002). */
    val pdfToImages: PdfToImages by lazy { PdfToImages(documentRasterizer, pageRasterizer, dispatchers) }

    /** A PDF's pages as raw pixels, for the archival exports, which must not pass through a JPEG (FR-CNV-013). */
    val pageRasterizer: RgbPageRasterizer by lazy { IsolatedDocumentRasterizer(isolatedPdfEngine) }

    /** A PDF's pages as lossless PNG files or one multi-page TIFF (FR-CNV-013). */
    val archivalImages: ArchivalImages by lazy {
        ArchivalImages(pageRasterizer, documentRasterizer, imageOps, conversionWorkspace, dispatchers)
    }

    /** A comic archive (.cbz) as a PDF, through the same picture path as Images to PDF (FR-CNV-011). */
    val comicToPdf: ComicToPdf by lazy { ComicToPdf(imagesToPdf, conversionWorkspace, dispatchers) }

    /** The document converter the XPS conversion runs on: MuPDF, which opens XPS through its own handler (FR-CNV-011). */
    val pdfDocumentConverter: PdfDocumentConverter by lazy { MuPdfDocumentConverter(dispatchers) }

    /** An XPS document as a PDF, with its pages and bookmarks (FR-CNV-011). */
    val xpsToPdf: XpsToPdf by lazy { XpsToPdf(pdfDocumentConverter, dispatchers) }

    /** The app's bundled face, as the typeface the flowed-text PDFs are set in (FR-CNV-011). */
    val flowTypefaces: FlowTypefaces by lazy { FlowTypefaces(regular = bundledBodyTypeface(application)) }

    /** A web page the person asked to import, fetched through the egress client with their approval (FR-CNV-011). */
    val webPages: WebPages by lazy { WebPages(EgressWebTransport(egressHttp)) }

    /** Plain text, Markdown, HTML, EPUB, FB2 and web pages as PDFs (FR-CNV-011). */
    val flowToPdf: FlowToPdf by lazy { FlowToPdf(flowTypefaces, webPages, pdfEditor, dispatchers) }

    /** Where a conversion writes the PDF it hands to the library. App storage, because the import reads it later. */
    val conversionWorkspace: ConversionWorkspace by lazy {
        ConversionWorkspace(File(application.filesDir, "conversions"))
    }

    /** The Tools hub's Recent row, kept in its own settings file (FR-LIB-009). */
    val recentTools: RecentTools by lazy {
        SettingsRecentTools(settingsStoreFactory.create("tools", ToolUsage.serializer(), ToolUsage()))
    }

    /** The library's documents, for a tool that works on one (FR-LIB-009). */
    val toolDocuments: ToolDocuments by lazy { RepositoryToolDocuments(documentRepository) }

    val importJob: ImportJob by lazy {
        ImportJob(
            repository = documentRepository,
            persistence = capturePersistence,
            images = imageImporter,
            documents = documentRasterizer,
            requester = pipelineScheduler,
            dispatchers = dispatchers,
            tier = { deviceTier },
            detector = stillDetector,
            pictureTitlePrefix = application.getString(R.string.import_picture_title_prefix),
            pdfText = pdfTextIndex,
        )
    }

    /**
     * A PDF document's own text in the search index, and its name read from it (A9-D02). The text is read in the isolated parser, as
     * an imported file is; pages without text wait for the background reading, which asks the person's charging rule.
     */
    val pdfTextIndex: app.openscanner.core.domain.importing.PdfTextIndex by lazy {
        app.openscanner.core.domain.importing.PdfTextIndex(
            repository = documentRepository,
            engine = isolatedPdfEngine,
            dispatchers = dispatchers,
            naming = { id, pages, mayRename -> documentNamingStage.runOnText(id, pages, mayRename) },
            // A file just read with pages that have no text is read now, not when the phone is next charging (D3-015).
            onOcrNeeded = { applicationScope.launch { runCatching { askForFreshReading() } } },
            rasterizer = documentRasterizer,
            recognizers = recognizerRegistry,
            languages = { ocrJob.languages() },
        )
    }

    /** Queues the background reading when it is on and has pages to read, under the person's charging rule (M1 1.21-03). */
    private suspend fun askForBackfill() {
        val settings = settingsStoreFactory
            .create("recognition", RecognitionSettings.serializer(), RecognitionSettings.Default)
            .get()
        if (settings.enabled && settings.backfill && ocrBackfill.pending() > 0) {
            ocrBackfillScheduler.enqueue(whileCharging = settings.backfillWhileCharging)
        }
    }

    /**
     * Queues the prompt reading of imported PDF pages without text when text recognition is on (D3-015). The charging rule and the
     * background switch are for catching up on old pages; a new file is read at once, as a new scan is.
     */
    private suspend fun askForFreshReading() {
        val settings = settingsStoreFactory
            .create("recognition", RecognitionSettings.serializer(), RecognitionSettings.Default)
            .get()
        if (settings.enabled) ocrBackfillScheduler.enqueueFresh()
    }

    /** A scan's PDF copy, for the PDF tools a scan is offered (critique 2026-10-26). */
    val makePdfCopy: MakePdfCopy by lazy { MakePdfCopy(exportDocument, documentRepository, dispatchers) }

    /** The PDF a recipe or automation run reads: a PDF document's file, or a scan exported for the run and kept until it ends (X7-011). */
    val runSourcePdfs: app.openscanner.core.domain.export.RunSourcePdfs by lazy {
        app.openscanner.core.domain.export.RunSourcePdfs(
            documents = documentRepository,
            export = exportDocument,
            folder = File(application.cacheDir, "run-sources"),
            dispatchers = dispatchers,
        )
    }

    /** The person's export presets and the built-in ones (M1 1.11-09). */
    val presetRepository: PresetRepository by lazy { PresetRepository(database.exportPresetDao(), dispatchers) }

    /** The one export entry point share, save and print all use (ARD 13.1). */
    val exportDocument: ExportDocument by lazy {
        ExportDocument(
            exporters = exporters,
            fileStore = fileStore,
            // A share-safe copy's masks are painted here, on the copy the writer receives; the render itself is never changed.
            pageSource = MaskingPageSource(
                base = RenderedPageSource(
                    renderer = pageRenderer,
                    pagesOf = { document -> documentRepository.pages(document.id) },
                    dispatchers = dispatchers,
                    imageOps = imageOps,
                    // The export cache is keyed on this: a text layer read after an export is in the next one.
                    textStateOf = { page ->
                        ocrJob.readRecorded(page)?.let {
                            "${it.engine}|${it.engineVersion}|${it.userEdited}|${OcrText.of(it).hashCode()}"
                        }.orEmpty()
                    },
                ),
                imageOps = imageOps,
            ),
            dispatchers = dispatchers,
            pdfEditor = pdfEditor,
            documents = documentRepository,
        )
    }

    /**
     * The imaging operations. One instance serves the renderer, the detector's filter path and the
     * preview thumbnails, so the decode bounds and the encoder quality are decided in one place.
     */
    val imageOps: ImageOps by lazy {
        AndroidImageOps(
            dispatchers,
            maxWarpPixels = tierPolicy.maxRenderPixels,
            pixelParallelism = tierPolicy.workerParallelism,
            decodeLongEdgePx = tierPolicy.decodeLongEdgePx,
            // S6-D01 (SH1): the colour looks divide out hand and book shadows with the shadow model first.
            // The runtime is asked for on the first render, on a worker thread, never while the pipeline is built (DF1).
            pageLighting = app.openscanner.engine.imaging.ml.MlShadowLight(
                runtime = { ortRuntime },
                modelBytes = {
                    application.assets.open(app.openscanner.engine.imaging.ml.ShadowLightModel.ASSET_PATH).use { it.readBytes() }
                },
                onUnavailable = { reason ->
                    android.util.Log.w("OpenScannerFilters", "Shadow model unavailable, colour looks use the classic pass: $reason")
                },
            ),
        )
    }

    /** The operations a recipe may carry that this build knows how to run (M1 1.17). */
    val recipeOps: OpRegistry by lazy {
        OpRegistry(
            listOf(
                DewarpOp(),
                FingerRemovalOp(),
                FadedRestoreOp(),
                ColorDropoutOp(),
                GridRemovalOp(),
                NormalizePageOp(),
                InpaintOp(),
                BlurOp(),
                StampOp(),
            ),
        )
    }

    /** The render pipeline's own steps, in the order ARD 8 fixes (ADR-0014). */
    val renderPipeline: RenderPipeline by lazy {
        RenderPipeline(
            listOf(
                WarpStep(imageOps),
                // The recipe's operations (M1 1.17-01) run on the flattened page, before it is turned and filtered.
                RecipeOpStep(recipeOps, NativePixelCodec),
                RotateStep(imageOps),
                FilterStep(imageOps),
                ComposeStep(imageOps),
                // What was erased by hand is painted last, on the finished picture (M1 1.19).
                RecipeOpStep(recipeOps, NativePixelCodec, stage = OpStage.LATE),
            ),
            // A render holds its page's picture from the first step that changes it to the encode, so no more renders than the
            // imaging engine's own pixel bound are let in at once (A2-D05).
            rendersAtOnce = tierPolicy.workerParallelism,
        )
    }

    /** Page renders, cached by recipe hash and engine versions (ARD 7.4). */
    val filterSwatches: FilterSwatches by lazy { FilterSwatches(pageRenderer, imageOps, fileStore, dispatchers) }

    /** The barcode reader on zxing-cpp (M1 1.7-07); one instance, because it holds no state worth recreating. */
    val barcodeDecoder: BarcodeDecoder by lazy { ZxingBarcodeDecoder(dispatchers) }

    /**
     * The barcode reader for stored pages: the split at separator sheets reads a still, where the zxing comments say the
     * thorough search belongs. The live reader above stays quick for each camera frame (A1c-026).
     */
    val thoroughBarcodeDecoder: BarcodeDecoder by lazy { ZxingBarcodeDecoder(dispatchers, tryHarder = true) }

    /** The log of what the barcode mode read (M1 1.7-09). */
    val barcodeHistory: BarcodeHistory by lazy { BarcodeHistory(database.barcodeScanDao(), dispatchers, SealedText(secretAead)) }

    val sheetComposer: SheetComposer by lazy {
        SheetComposer(pageRenderer, imageOps, documentRepository, fileStore, dispatchers)
    }

    val pageRenderer: PageRenderer by lazy {
        PageRenderer(fileStore = fileStore, pipeline = renderPipeline, dispatchers = dispatchers)
    }

    /** ONNX Runtime, configured once for this device (D4); every model engine opens its sessions here. */
    val ortRuntime: OrtRuntime by lazy { OrtRuntime(deviceTier) }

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
            corners = MlCornerRefiner(
                runtime = ortRuntime,
                modelBytes = { application.assets.open(CornerRefinerModel.ASSET_PATH).use { it.readBytes() } },
            ),
            // S4-005: a still's first outline is judged by the page mask; the live preview keeps page_corners_v3 alone.
            stillPages = app.openscanner.engine.imaging.ml.MlPageMask(
                runtime = ortRuntime,
                modelBytes = {
                    application.assets.open(app.openscanner.engine.imaging.ml.PageMaskModel.ASSET_PATH).use { it.readBytes() }
                },
                onUnavailable = { reason ->
                    android.util.Log.w("OpenScannerDetector", "Page mask unavailable, stills use the corner detector: $reason")
                },
            ),
            onStillTiming = { line -> android.util.Log.i("OpenScannerDetector", line) },
        )
        DetectorRegistry(
            detectors = listOf(TrackedDetector(learned, LkQuadTracker()), ClassicDocumentDetector()),
            preferMl = true,
        )
    }

    /**
     * The egress ledger, and the policy that decides what may leave (M1 1.9-02).
     *
     * The consent is the person's stored choice, read at start-up. Until it has been read it is
     * [EgressConsent.None], which is what a fresh install is: nothing leaves until the person turns something on, and
     * the *absence* of a stored choice is refusal rather than permission.
     */
    private val egressConsent = kotlinx.coroutines.flow.MutableStateFlow(EgressConsent.None)

    private val privacyStore by lazy {
        settingsStoreFactory.create("privacy", PrivacySettings.serializer(), PrivacySettings.Default)
    }

    /** Reads the stored consent into [egressConsent] and keeps it current; called once at start-up. */
    fun startPrivacy() {
        applicationScope.launch {
            privacyStore.flow.collect { stored ->
                egressConsent.value =
                    EgressConsent.entries.firstOrNull { it.name == stored.consent } ?: EgressConsent.None
            }
        }
    }

    /** The ledger, in the database, so it survives a restart. */
    val egressAuditLog: EgressAuditLog by lazy {
        ledger ?: RoomEgressAuditLog(database.egressEntryDao(), dispatchers)
    }

    val egressClient: EgressClient by lazy {
        // The offline build (FR-SEC-014) has no INTERNET permission; nothing may even be attempted, whatever was stored.
        EgressClient(egressAuditLog, dispatchers) { if (BuildConfig.OFFLINE) EgressConsent.None else egressConsent.value }
    }

    /**
     * Changes what may leave the device and stores it, returning whether it was stored (X7-010). The write is a `tryUpdate`, so a disk
     * that refuses it is an answer here rather than an exception lost in a launched job. On a refusal, a consent that would let more
     * leave the device is taken back to the one before, so nothing is sent on a choice that was not kept; a narrower one holds for
     * this run, because refusing more is always safe, and the stored one returns at the next start.
     */
    suspend fun trySetEgressConsent(consent: EgressConsent): Boolean {
        val before = egressConsent.value
        egressConsent.value = consent
        // Not cancellable: a screen that closes while the write is under way must not leave the memory and the disk disagreeing.
        val saved = withContext(kotlinx.coroutines.NonCancellable) {
            privacyStore.tryUpdate { it.copy(consent = consent.name) }
        }
        if (!saved) {
            OsLog.w("Privacy", "the consent change was not saved")
            if (consent.widens(before)) egressConsent.value = before
        }
        return saved
    }

    /**
     * [trySetEgressConsent] for a caller that cannot wait: the change applies now and the write follows. A refused write is still
     * logged and a wider consent still taken back; a screen that must tell the person uses [egressConsentWriter] instead.
     */
    fun setEgressConsent(consent: EgressConsent) {
        egressConsent.value = consent
        applicationScope.launch { trySetEgressConsent(consent) }
    }

    /** The consent write that reports a refused write (X7-010), for the screens that change consent. */
    val egressConsentWriter: app.openscanner.core.security.EgressConsentWriter =
        app.openscanner.core.security.EgressConsentWriter { consent -> trySetEgressConsent(consent) }

    /** Whether a pack may be downloaded over mobile data (Settings, Languages). */
    val privacySettings: TypedSettingsStore<PrivacySettings> get() = privacyStore

    /**
     * Every secret the app holds, sealed under the Keystore-wrapped Tink key (FR-SEC-005, ADR-0007).
     *
     * The file is in `noBackupFilesDir`, so cloud backup and device transfer leave it out. The AEAD is made on first use,
     * not here, so the cold start does not open the Keystore for a lock it does not yet need.
     */
    val secretStore: SecretStore by lazy {
        SecretStore(secretAead, File(application.noBackupFilesDir, "secrets.json"))
    }

    /**
     * The one AEAD every sealed value uses: the secret store, and the text of the barcode history (FR-SEC-005). Made on first
     * use, so the Keystore is opened by the first secret read or write and not by the cold start.
     */
    private val secretAead by lazy { KeystoreSecretAead.deferred(application) }

    private val securityStore by lazy {
        settingsStoreFactory.create(SecuritySettings.STORE, SecuritySettings.serializer(), SecuritySettings.Default)
    }

    /** The app lock: the PIN, the biometric, the timeout and the wrong-PIN wait (FR-SEC-004). */
    val appLockController: AppLockController by lazy {
        AppLockController(
            settings = securityStore,
            secrets = secretStore,
            hasher = PinHasher(),
            clock = SystemLockClock,
            biometricAvailable = { BiometricPrompting.canUse(application) },
            scope = applicationScope,
            // The home widget draws titles and covers that the lock decides whether to show, so it redraws when the lock changes (R12a-012).
            onLockChanged = { applicationScope.launch { WidgetUpdates.libraryChanged(application) } },
        )
    }

    /** The document screen's remembered layout, pages or grid (R.8, D9). */
    val documentViewSettings: TypedSettingsStore<DocumentViewSettings> by lazy {
        settingsStoreFactory.create("document_view", DocumentViewSettings.serializer(), DocumentViewSettings.Default)
    }

    /** How the library is laid out and ordered (M2 2.1, FR-LIB-003); kept per install, not in the database. */
    val libraryViewSettings: TypedSettingsStore<LibraryViewSettings> by lazy {
        settingsStoreFactory.create("library_view", LibraryViewSettings.serializer(), LibraryViewSettings.Default)
    }

    /** How many earlier versions of each document are kept (FR-LIB-012); kept per install, like the view settings. */
    val versionSettings: TypedSettingsStore<VersionSettings> by lazy {
        settingsStoreFactory.create("versions", VersionSettings.serializer(), VersionSettings.Default)
    }

    /** The colours and widths annotate mode used last (M3 3.3, FR-ANN-005); kept per install, like the view settings. */
    val annotationStyleSettings: TypedSettingsStore<AnnotationStyleSettings> by lazy {
        settingsStoreFactory.create("annotation_styles", AnnotationStyleSettings.serializer(), AnnotationStyleSettings.Default)
    }

    /** Where installed packs live: `files/models/<pack id>/`. */
    val packStore: PackStore by lazy { PackStore(File(application.filesDir, "models")) }

    val packInstaller: PackInstaller by lazy { PackInstaller(egressClient, packStore, dispatchers) }

    /** The application context, for a graph binding that needs Android resources or the content resolver (phase 2.4). */
    val androidContext: android.content.Context get() = application

    /** The HTTP helper every destination request goes through, so each one is in the ledger (phase 2.4, NFR-PRIV-001). */
    val egressHttp: EgressHttp by lazy { EgressHttp(egressClient) }

    /** Where a destination keeps its sign-in: Keystore-backed, and a value that cannot be read reads as signed out (FR-SND-006). */
    val secretVault: SecretVault by lazy { KeystoreSecretVault(application) }

    /** The destination profiles (M7 7.1, FR-SND-008): one-tap destinations with their own format, folder and naming. */
    val destinationProfiles: DestinationProfileRepository by lazy {
        DestinationProfileRepository(database.destinationProfileDao(), dispatchers)
    }

    /** The organisation's managed configuration (M7 7.6, FR-INT-004), as the platform reports it now. */
    val managedConfigSource: ManagedConfigSource by lazy { ManagedConfigSource(application) }

    /** What the organisation and this build allow: destinations, cloud, Wi-Fi transfer, AI, lock and screenshots (M7 7.6). */
    val enterprisePolicy: kotlinx.coroutines.flow.StateFlow<EnterprisePolicy> by lazy {
        managedConfigSource.config
            .map { EnterprisePolicy(it, BuildConfig.OFFLINE) }
            .stateIn(applicationScope, SharingStarted.Eagerly, EnterprisePolicy(managedConfigSource.config.value, BuildConfig.OFFLINE))
    }

    /** Whether the app runs in a managed work profile (FR-INT-005), read once. */
    val workProfile: Boolean by lazy { WorkProfile.isManaged(application) }

    /** The automation API's switch, key holders and event apps (M7 7.5, FR-WFL-004). */
    val automationSettings: TypedSettingsStore<AutomationSettings> by lazy {
        settingsStoreFactory.create("automation", AutomationSettings.serializer(), AutomationSettings.Default)
    }

    /** The upload queue's storage (phase 2.4, FR-SND-007): one row per document and destination. */
    val uploadQueue: UploadQueueRepository by lazy { UploadQueueRepository(database.uploadJobDao(), dispatchers) }

    val packDownloads: PackDownloadScheduler by lazy { PackDownloadScheduler(application) }

    val languagePacks: LanguagePackManager by lazy {
        LanguagePackManager(
            installer = packInstaller,
            sideloader = PackSideloader(packInstaller, packStore, dispatchers),
            store = packStore,
            dispatchers = dispatchers,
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
     * The semantic index (M6 6.4): each indexed page's text, cut into chunks, and the vectors a model writes for them.
     *
     * Chunks are written as the text is indexed, by [ocrStore] and by the reindexer. No embedder is installed in this build,
     * so the chunks carry no vectors and the vector search finds nothing; see [SemanticIndex].
     */
    val semanticIndex: SemanticIndex by lazy {
        SemanticIndex(database.semanticDao(), dispatchers, aiAllowed = { enterprisePolicy.value.aiAllowed })
    }

    /** Saved searches (FR-LIB-010): the query is stored, and the library is searched again each time it is opened. */
    val smartFolders: SmartFolders by lazy { SmartFolders(database.semanticDao(), dispatchers) }

    /** Questions in plain words: filters, words, the vector index when it has vectors, and an answer with citations (M6 6.4). */
    val naturalSearch: NaturalSearch by lazy {
        NaturalSearch(
            words = searchProvider,
            semantic = semanticIndex,
            semanticDao = database.semanticDao(),
            documents = database.documentDao(),
            pages = database.pageDao(),
            dispatchers = dispatchers,
        )
    }

    /** Builds the search index from the text on disk, which an upgrade and a crash both leave to be done (M1 1.10-05). */
    val searchReindexer: SearchReindexer by lazy {
        SearchReindexer(
            dao = database.searchDao(),
            dispatchers = dispatchers,
            onIndexed = { pageId, documentId, text -> semanticIndex.indexPage(pageId, documentId, text) },
        )
    }

    val searchReindexScheduler: SearchReindexScheduler by lazy { SearchReindexScheduler(application) }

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
            TrashPurgeWorker.resolver(
                actions = { app?.graphOrNull()?.documentActionsAccessor },
                trash = { app?.graphOrNull()?.trashRepositoryAccessor },
            ),
        )
        Workers.register(
            PipelineWorker::class.java,
            PipelineWorker.resolver { app?.graphOrNull()?.documentPipelineAccessor },
        )
        Workers.register(
            RenderRefreshWorker::class.java,
            RenderRefreshWorker.resolver { app?.graphOrNull()?.documentPipelineAccessor },
        )
        Workers.register(
            RuleScheduleWorker::class.java,
            RuleScheduleWorker.resolver { app?.graphOrNull()?.ruleEngineAccessor },
        )
        Workers.register(
            RecipeBatchWorker::class.java,
            RecipeBatchWorker.resolver { app?.graphOrNull()?.recipeEngineAccessor },
        )
        Workers.register(
            ImportWorker::class.java,
            ImportWorker.resolver { app?.container?.importJob },
        )
        Workers.register(
            UploadWorker::class.java,
            UploadWorker.resolver { app?.graphOrNull()?.sendQueueAccessor },
        )
        Workers.register(
            SearchReindexWorker::class.java,
            SearchReindexWorker.resolver { app?.container?.searchReindexer },
        )
        Workers.register(
            OcrBackfillWorker::class.java,
            OcrBackfillWorker.resolver(
                backfill = { app?.container?.ocrBackfill },
                enabled = {
                    app?.container?.settingsStoreFactory
                        ?.create("recognition", RecognitionSettings.serializer(), RecognitionSettings.Default)
                        ?.get()?.let { it.enabled && it.backfill } ?: true
                },
            ),
        )
        Workers.register(
            PackDownloadWorker::class.java,
            PackDownloadWorker.resolver(
                manager = { app?.graphOrNull()?.languagePacksAccessor },
                notifier = { app?.let { PackNotifications(it) } },
            ),
        )
        Workers.register(
            DueReminderWorker::class.java,
            DueReminderWorker.resolver({ app?.let { DueReminderNotifications(it) } }, { proactiveStore }),
        )
        Workers.register(
            VersionSweepWorker::class.java,
            VersionSweepWorker.resolver(
                versions = { app?.container?.documentRepository?.documentVersions },
                retention = { app?.container?.versionSettings?.get()?.toRetentionPolicy() ?: RetentionPolicy.DEFAULT },
            ),
        )
        Workers.register(
            BackupWorker::class.java,
            BackupWorker.resolver { app?.graphOrNull()?.scheduledBackupAccessor },
        )
        Workers.register(
            MigrationImportWorker::class.java,
            MigrationImportWorker.resolver {
                app?.let { a ->
                    MigrationImporter(
                        a,
                        a.container.importJob,
                        a.container.documentRepository,
                        a.container.folderRepository,
                        a.container.dispatchers,
                    )
                }
            },
        )
        Workers.register(
            LibraryExportWorker::class.java,
            LibraryExportWorker.resolver {
                app?.let { a ->
                    LibraryExporter(
                        a,
                        a.container.documentRepository,
                        a.container.folderRepository,
                        a.container.tagRepository,
                        a.container.extractedFieldRepository,
                        a.container.ocrJob,
                        a.container.exportDocument,
                        a.container.dispatchers,
                    )
                }
            },
        )
        Workers.drain()
    }

    /** Reads the pages whose text is missing, old or in the wrong language, in the background (M1 1.21-03). */
    val ocrBackfill: OcrBackfill by lazy { OcrBackfill(documentRepository, ocrJob, dispatchers, pdfs = pdfTextIndex) }

    val ocrBackfillScheduler: OcrBackfillScheduler by lazy { OcrBackfillScheduler(application) }

    /** A page's grade from its recorded text (M1 1.21-01). */
    val pageQualities: PageQualities by lazy { PageQualities(ocrJob) }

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
        // The stored consent is read first: until it is, the answer to every request is "no".
        startPrivacy()
        // The app lock reads its setting and decides the first state, which is locked when a lock is set up (FR-SEC-004).
        appLockController.start()
        // Plain-text secrets from earlier builds move into the sealed store once (FR-SEC-005). A failed run leaves its marker
        // unset, so the next start tries again.
        applicationScope.launch {
            runCatching { PlaintextMigration(secretStore, LegacySecretSources.all).runOnce() }
        }
        // Barcode text written before it was sealed is sealed now. Each launch finds only the rows still plain, so after the
        // first run this does nothing (FR-SEC-005). A failed run leaves the plain rows for the next launch.
        applicationScope.launch { runCatching { barcodeHistory.sealPlainRows() } }
        applicationScope.launch { (flagStore as? DataStoreFlagStore)?.prime() }
        applicationScope.launch {
            // Scheduling is the app's first genuine need for background work, and it is what initialises
            // WorkManager — on demand, never at process start (ARD 12.5, 16, NFR-PERF-001). The scheduler
            // initialises internally so there is no way to enqueue work without having done so.
            runCatching { trashScheduler.schedulePeriodic() }
            // Scheduled rules (monthly reports and the like) run once a day when they are due (M6 6.5, FR-WFL-002).
            RuleScheduleWorker.schedulePeriodic(application)
            // The version sweep applies the "Keep versions" choice once a day, when the phone is idle (FR-LIB-012).
            VersionSweepWorker.schedulePeriodic(application)
            // Pages an earlier build drew are drawn again once, in the background, so the library and the viewer show what an
            // export would (D6). A start with nothing stale costs a read of the pages' keys.
            runCatching { RenderRefreshWorker.schedule(application) }
        }
        applicationScope.launch {
            runCatching { capturePersistence.reconcileAtStartup() }
            // Voice-note recordings a death left without a note are removed (R14a-017).
            runCatching { noteRepository.sweepOrphanRecordings() }
            // The export of a scan returned to another app by URI and not kept was left for the caller to read; it goes now.
            runCatching { fileStore.sweepOrphanExports { documentRepository.allDocumentIds().map { it.value }.toSet() } }
            // Staged import copies whose work never ran (a death between staging and queueing) are not reclaimed by anything
            // else, so a day-old batch goes here.
            runCatching { importStager.sweepStale() }
            // A scan's PDF kept for an automation or recipe run whose end was never reported goes after a week (X7-011).
            runCatching { runSourcePdfs.sweep() }
            // PDF documents made before their titles were indexed get their search row (a no-op once every one has it).
            runCatching { documentRepository.indexPdfTitles() }
        }
        // "Continue <last document>" on the launcher follows the newest document (M1 1.13-01). The query re-runs on every document
        // write, so only a change to the newest document itself republishes the shortcut and redraws the widgets.
        applicationScope.launch {
            runCatching {
                documentRepository.observeRecent(1)
                    .map { it.firstOrNull() }
                    .distinctUntilChanged()
                    .collect { last ->
                        ScanShortcuts.publishContinue(application, last?.id?.value, last?.title)
                        WidgetUpdates.libraryChanged(application)
                    }
            }
        }
        // Documents made before page fingerprints could be read get theirs, so a new import can be found as their duplicate (M6 6.3).
        // One query once every document has them.
        applicationScope.launch {
            runCatching { proactiveStage.backfill() }.onFailure { OsLog.w("Proactive", "fingerprint backfill failed") }
        }
        // A PDF document with no card picture gets one: a tool's result (merge, split, the workbench) is made without one, and so
        // were the ones made before this ran. Each is tried once per process, so a PDF that cannot be drawn is not tried forever.
        applicationScope.launch {
            val tried = HashSet<String>()
            runCatching {
                documentRepository.observeLive().collect { live ->
                    live.filter { it.kind == DocumentKind.PDF && it.coverThumbPath == null && tried.add(it.id.value) }.forEach { document ->
                        val file = documentRepository.pdfFile(document.id) ?: return@forEach
                        val cover = runCatching {
                            documentRasterizer.render(file, 0, ImportJob.COVER_DPI, ImportJob.COVER_LONG_EDGE_PX)?.jpeg
                        }.getOrNull()
                        if (cover != null) documentRepository.refreshPdfCover(document.id, cover)
                    }
                }
            }.onFailure { OsLog.w("PdfCovers", "cover backfill stopped") }
        }
        // Pages with text on disk and no row in the index are indexed in the background (M1 1.10-05).
        applicationScope.launch {
            runCatching { if (searchReindexer.hasWork()) searchReindexScheduler.enqueue() }
        }
        // Pages with no text, text from an older engine, or text in a language no longer wanted are read in the background
        // (M1 1.21-03). Asked at every start: the question is one query, and it is what makes an update's better engine
        // reach the scans that were made before it.
        applicationScope.launch {
            // PDF documents whose text was never read (imported before A9-D02), or whose file a tool rewrote, are read first, so their
            // pages without text are counted in what the background reading has to do.
            runCatching { pdfTextIndex.catchUp() }.onFailure { OsLog.w("PdfText", "catching up stopped") }
            runCatching { askForBackfill() }
        }
        // The camera provider is warmed in the background so the first tap on Scan finds it ready (spike S12).
        applicationScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            CameraXFacade.warm(application)
        }
    }
}

/**
 * The documents among [hitIds] that are still live, in the order the search gave them (R09a-011). The full-text index keeps the words of a
 * document that went to Trash, so a "See also" list asks each hit whether it is live: a trashed or purged document is never offered.
 */
internal suspend fun liveDocumentIds(hitIds: Collection<String>, isLive: suspend (DocumentId) -> Boolean): Set<DocumentId> {
    val live = LinkedHashSet<DocumentId>()
    for (id in hitIds.distinct()) {
        val documentId = DocumentId(id)
        if (isLive(documentId)) live += documentId
    }
    return live
}
