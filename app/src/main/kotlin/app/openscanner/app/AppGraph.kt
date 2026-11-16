// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.app.Application
import android.content.Context
import app.openscanner.app.shell.settingsSectionsOf
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.TierPolicy
import app.openscanner.core.data.barcode.BarcodeHistory
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.card.CardRepository
import app.openscanner.core.data.document.DocumentFileChanges
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.form.FillProfileRepository
import app.openscanner.core.data.home.HomeTileRepository
import app.openscanner.core.data.kit.KitRepository
import app.openscanner.core.data.money.ExpenseRepository
import app.openscanner.core.data.money.FinancialReadRepository
import app.openscanner.core.data.money.WarrantyRepository
import app.openscanner.core.data.note.LinkRepository
import app.openscanner.core.data.note.NoteRepository
import app.openscanner.core.data.pdf.ExternalPdfRepository
import app.openscanner.core.data.pdf.PdfPasswordRepository
import app.openscanner.core.data.pdf.PdfReadingRepository
import app.openscanner.core.data.pdf.PdfViewStateRepository
import app.openscanner.core.data.people.PersonRepository
import app.openscanner.core.data.rules.RuleStore
import app.openscanner.core.data.send.DestinationProfileRepository
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.data.signature.SignatureRepository
import app.openscanner.core.data.storage.StorageRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.data.undo.PendingDeleteCommitter
import app.openscanner.core.data.undo.PendingDeleteFile
import app.openscanner.core.data.undo.PendingDeletes
import app.openscanner.core.data.undo.SettingsPendingDeleteStore
import app.openscanner.core.data.versions.DocumentVersions
import app.openscanner.core.database.OpenScannerDatabase
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.annotation.AnnotationStyleSettings
import app.openscanner.core.datastore.document.DocumentViewSettings
import app.openscanner.core.datastore.library.LibraryViewSettings
import app.openscanner.core.datastore.privacy.PrivacySettings
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.datastore.signature.SignatureSettings
import app.openscanner.core.datastore.versions.VersionSettings
import app.openscanner.core.domain.convert.ArchivalImages
import app.openscanner.core.domain.convert.ComicToPdf
import app.openscanner.core.domain.convert.ConversionWorkspace
import app.openscanner.core.domain.convert.FlowToPdf
import app.openscanner.core.domain.convert.ImagesToPdf
import app.openscanner.core.domain.convert.PdfToImages
import app.openscanner.core.domain.convert.PdfToOffice
import app.openscanner.core.domain.convert.XpsToPdf
import app.openscanner.core.domain.correspondent.CorrespondentRepository
import app.openscanner.core.domain.diagnostics.DiagnosticsProvider
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.document.PageOperations
import app.openscanner.core.domain.evidence.EvidenceService
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.domain.export.MakePdfCopy
import app.openscanner.core.domain.export.PresetRepository
import app.openscanner.core.domain.extract.DocumentFieldsRepository
import app.openscanner.core.domain.extract.DocumentFieldsStage
import app.openscanner.core.domain.extract.ExpiryReader
import app.openscanner.core.domain.fields.CustomFieldRepository
import app.openscanner.core.domain.filter.FilterRegistry
import app.openscanner.core.domain.filter.FilterSpec
import app.openscanner.core.domain.idphoto.IdPhotoMaker
import app.openscanner.core.domain.imaging.FilterSwatches
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.domain.imaging.SheetComposer
import app.openscanner.core.domain.imaging.StillPageDetector
import app.openscanner.core.domain.importing.ImportScheduler
import app.openscanner.core.domain.importing.ImportStager
import app.openscanner.core.domain.kit.KitExporter
import app.openscanner.core.domain.money.MoneyActions
import app.openscanner.core.domain.naming.ExtractedFieldRepository
import app.openscanner.core.domain.ocr.OcrBackfillScheduler
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.organize.OrganizeActions
import app.openscanner.core.domain.pack.PackDownloadScheduler
import app.openscanner.core.domain.pdf.FormDesignApi
import app.openscanner.core.domain.pdf.GarbledPageFallback
import app.openscanner.core.domain.pdf.PdfStructureActions
import app.openscanner.core.domain.pdf.PdfToolApi
import app.openscanner.core.domain.pdf.workbench.PdfWorkbenchApi
import app.openscanner.core.domain.pipeline.DocumentPipeline
import app.openscanner.core.domain.proactive.ProactiveInsights
import app.openscanner.core.domain.proactive.ProactiveStore
import app.openscanner.core.domain.proactive.ReminderScheduler
import app.openscanner.core.domain.quality.PageQualities
import app.openscanner.core.domain.recipe.RecipeEngine
import app.openscanner.core.domain.recipe.RecipeLibrary
import app.openscanner.core.domain.recipe.RecipeRunHistory
import app.openscanner.core.domain.recipe.RecipeRunHost
import app.openscanner.core.domain.recipe.RecipeStepExecutor
import app.openscanner.core.domain.recipe.RecipeStepRegistry
import app.openscanner.core.domain.recipe.WorkRecipeRunHost
import app.openscanner.core.domain.rules.AutomationCopies
import app.openscanner.core.domain.rules.AutomationMoney
import app.openscanner.core.domain.rules.RuleDocuments
import app.openscanner.core.domain.rules.RuleEngine
import app.openscanner.core.domain.rules.RuleSender
import app.openscanner.core.domain.search.NaturalSearch
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.domain.search.SmartFolders
import app.openscanner.core.domain.suggest.SuggestionActions
import app.openscanner.core.domain.suggest.SuggestionRepository
import app.openscanner.core.domain.table.DocumentTablesStage
import app.openscanner.core.domain.work.WorkActionHandler
import app.openscanner.core.domain.work.WorkLedger
import app.openscanner.core.domain.work.WorkManagerWorkReporter
import app.openscanner.core.domain.work.WorkReporter
import app.openscanner.core.enterprise.EnterprisePolicy
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.security.EgressAuditLog
import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.LanguagePackManager
import app.openscanner.core.security.SecretVault
import app.openscanner.core.ui.NetworkSlice
import app.openscanner.core.ui.SettingsSection
import app.openscanner.engine.barcode.BarcodeDecoder
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.engine.imaging.ImageImporter
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfOverlayWriter
import app.openscanner.engine.pdf.isolated.IsolatedPdfEngine
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.feature.applock.api.AppLock
import app.openscanner.feature.applock.api.AppLockConfirmation
import app.openscanner.feature.applock.impl.AppLockController
import app.openscanner.feature.applock.impl.LockClock
import app.openscanner.feature.applock.impl.SystemLockClock
import app.openscanner.feature.automation.impl.AutomationService
import app.openscanner.feature.automation.impl.AutomationSettings
import app.openscanner.feature.backup.impl.ScheduledBackup
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.contract.EvidenceCapture
import app.openscanner.feature.camera.contract.TextGrabber
import app.openscanner.feature.convert.impl.ImportQueue
import app.openscanner.feature.convert.impl.PickedFiles
import app.openscanner.feature.provider.impl.LibraryAppSearch
import app.openscanner.feature.provider.impl.LibraryReadService
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.feature.sendto.api.RecentShareControl
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.impl.AutoExportCoordinator
import app.openscanner.feature.sendto.impl.SendQueue
import app.openscanner.feature.tools.impl.RecentTools
import app.openscanner.feature.tools.impl.ToolDocuments
import app.openscanner.feature.transfer.impl.TransferDebugLoopback
import app.openscanner.feature.transfer.impl.TransferPolicy
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Multibinds
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.createGraphFactory
import dev.zacsweers.metrox.viewmodel.ViewModelGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow

/**
 * The application's dependency graph (ADR-0008, M1 task 1.1-19).
 *
 * **This is the skeleton, and it is deliberately small.** ADR-0008 says *"The dependency graph (DI root)
 * lives in `app`"* and *"the graph is created lazily. Nothing in it is initialized eagerly at startup."*
 * Nothing has been moved out of [AppContainer] yet: the graph provides one thing, which is enough to prove
 * that a graph compiles here, that the compiler plugin runs as part of this build's own compilation, and
 * that the generated implementation can be created and used at runtime.
 *
 * ## Why it is a partial migration and not a rewrite
 *
 * `AppContainer` holds roughly forty lazily-created values and every screen reaches them through it. Moving
 * them all at once would be one commit nobody can review and a failure that could be anywhere. The
 * contribution points ADR-0008 names — `EntryInstaller`, `SettingsSection`, `CaptureMode`, `Exporter`,
 * `PipelineStep`, `DocumentDetector`, `TextRecognizer` — are the part that *gains* from Metro, because
 * multibindings replace the hand-written lists in `ShellContributions.kt`, and they move next. Plain
 * constructor injection of a repository or a store already works through the container.
 *
 * ## Scope
 *
 * `@SingleIn(AppScope::class)` on every provider, because the graph is the application's: one instance per
 * process, which is what [AppContainer] already gives each of its `by lazy` values. A `@Provides` left
 * unscoped would create a new object per injection — a silent behavioural change rather than a compile
 * error, which is the worst kind for a DI migration to introduce.
 */
@DependencyGraph(AppScope::class)
interface AppGraph : ViewModelGraph {
    /**
     * Every navigation entry the build contributed (ADR-0014).
     *
     * **This replaces a hand-written list, which is the point of the whole migration.** `ShellContributions`
     * used to name all eight installers explicitly, so adding a feature meant editing two files and a
     * feature that nobody remembered to add failed silently — its screens simply did not exist. A
     * `@ContributesIntoSet` contribution is found by the compiler instead.
     *
     * `@Multibinds(allowEmpty = true)` rather than a `Set` accessor alone: a build with no contributions
     * must resolve to an empty set rather than fail to compile, because a graph that cannot be created at
     * all is a worse failure than one with no destinations.
     *
     * The order the shell installs them in is still `EntryInstaller.order`, read by the caller. A `Set` has
     * no order, and Navigation 3 needs a deterministic one.
     */
    @Multibinds(allowEmpty = true)
    val entryInstallers: Set<EntryInstaller>

    /**
     * Every tool the Tools hub lists (FR-LIB-009, ADR-0014).
     *
     * The same shape as [entryInstallers]: a feature contributes a `ToolDescriptor` with `@ContributesIntoSet` and the hub
     * receives it here, with no list to edit. `allowEmpty` for the same reason: a build with no tools still has a hub.
     */
    @Multibinds(allowEmpty = true)
    val toolDescriptors: Set<ToolDescriptor>

    /** What each feature does when a held delete settles (Milestone R D4); none is fine. */
    @Multibinds(allowEmpty = true)
    val pendingDeleteCommitters: Set<PendingDeleteCommitter>

    /** Held deletes: an undoable delete with no Trash home, persisted so a process death settles it (R.1). */
    @Provides
    @SingleIn(AppScope::class)
    fun pendingDeletes(container: AppContainer, committers: Set<PendingDeleteCommitter>): PendingDeletes = PendingDeletes(
        store = SettingsPendingDeleteStore(
            container.settingsStoreFactory.create(PendingDeleteFile.STORE, PendingDeleteFile.serializer(), PendingDeleteFile.Default),
        ),
        committers = committers,
        scope = container.applicationScope,
    )

    val pendingDeletesAccessor: PendingDeletes

    /** The work ledger for the shell's work chip and its sheet (R.4). */
    val workLedgerAccessor: WorkLedger

    /** How each removable kind is put back or deleted for good (R.2, D3), contributed by the feature that owns it. */
    @Multibinds(allowEmpty = true)
    val trashKindHandlers: Set<TrashKindHandler>

    /** The pieces of the one Network page, each owned by the module whose consent it is (R.13b). */
    @Multibinds(allowEmpty = true)
    val networkSlices: Set<NetworkSlice>

    /** The one Trash: documents in Trash plus every other removed thing (R.2). */
    @Provides
    @SingleIn(AppScope::class)
    fun trashRepository(container: AppContainer, handlers: Set<TrashKindHandler>): TrashRepository = TrashRepository(
        items = container.database.trashItemDao(),
        documents = container.documentRepository,
        handlers = handlers,
        dispatchers = container.dispatchers,
    )

    val trashRepositoryAccessor: TrashRepository

    /** Sources of background work other than WorkManager (the send queue, local transfer) for the work chip (P2). */
    @Multibinds(allowEmpty = true)
    val workReporters: Set<WorkReporter>

    /** Stop / Send now / Try again for WorkManager jobs, by kind. */
    @Multibinds(allowEmpty = true)
    val workActionHandlers: Set<WorkActionHandler>

    /** Every background job in one list, for the work chip and its sheet (R.1, P2). */
    @Provides
    @SingleIn(AppScope::class)
    fun workLedger(
        context: Context,
        reporters: Set<WorkReporter>,
        handlers: Set<WorkActionHandler>,
        documents: DocumentRepository,
    ): WorkLedger =
        WorkLedger(reporters + WorkManagerWorkReporter(context, handlers) { id -> documents.document(DocumentId(id))?.title })

    /**
     * The app's navigator (ADR 5.2 rule 1).
     *
     * **The first binding that comes from [AppContainer], and the model for the rest.** The container stays
     * the thing that creates and owns it; the graph's only job is to make it injectable, so a contributed
     * `EntryInstaller` can receive one without `ShellContributions` constructing that installer by hand.
     *
     * `@SingleIn(AppScope::class)` is not decoration: an unscoped `@Provides` returns a new value per
     * injection. Here that would hand two installers two different navigators, only one of which the shell
     * had attached its back stack to — a navigation bug that compiles.
     *
     * Taking [AppContainer] as a parameter is deliberate and is how the container enters the graph: Metro
     * resolves it from the create-call, so `createAppGraph(container)` is the single point where the
     * container and the graph meet. Nothing mutates the container through the graph.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun navigator(container: AppContainer): AppNavigator = container.navigator

    /**
     * The document store. The second binding, and the one six of the eight installers need.
     *
     * `DocumentRepository` is what makes `LibraryEntries`, `CameraEntries`, `EditorEntries`,
     * `SendToEntries`, `DocumentEntries` and `SearchEntries` contributable, so it is the binding that
     * unblocks the bulk of this migration.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun documentRepository(container: AppContainer): DocumentRepository = container.documentRepository

    /**
     * The document commands, separated from the repository because most callers want one or the other.
     *
     * They come from the same container and are already singletons there, so providing both is not two
     * sources of truth — it is two *names* for two different objects the container owns.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun documentActions(container: AppContainer): DocumentActions = container.documentActions

    /** The PDF tools the page-tool ViewModels call (phase 3.5). The container owns the one instance, so every screen writes through the same rules. */
    @Provides
    @SingleIn(AppScope::class)
    fun pdfToolApi(container: AppContainer): PdfToolApi = container.pdfToolActions

    /** The page workbench the workbench ViewModel calls (phase 5.1), through the one instance the container owns. */
    @Provides
    @SingleIn(AppScope::class)
    fun pdfWorkbenchApi(container: AppContainer): PdfWorkbenchApi = container.pdfWorkbenchActions

    /** The form designer's document operations (M4 4.2), which its screen opens and saves through. */
    @Provides
    @SingleIn(AppScope::class)
    fun formDesignApi(container: AppContainer): FormDesignApi = container.formDesignActions

    @Provides
    @SingleIn(AppScope::class)
    fun documentPipeline(container: AppContainer): DocumentPipeline = container.documentPipeline

    @Provides
    @SingleIn(AppScope::class)
    fun pageOperations(container: AppContainer): PageOperations = container.pageOperations

    @Provides
    @SingleIn(AppScope::class)
    fun stillDetector(container: AppContainer): StillPageDetector = container.stillDetector

    /*
     * The rest of what the eight navigation installers need.
     *
     * Added together, in one place, because they arrived together: with these the last six installers can be
     * contributed exactly as `LibraryEntries` was, and every one of them is a container accessor being made
     * injectable rather than a new object. The container still creates them; the graph only names them.
     *
     * **All `@SingleIn(AppScope::class)`, and that is not boilerplate.** An unscoped `@Provides` returns a new
     * value per injection, so `CapturePersistence` would become two objects, each with its own view of a
     * file store — and the failure would be a page written by one and not found by the other. The container
     * already returns the same instance for each of these, so scoping preserves its behaviour rather than
     * adding to it.
     */

    /**
     * The PDF reader the viewer opens documents with (M3 3.1). It routes by source: a library document is read in process, and a
     * document from outside the app is read in the isolated parser process (phase 4.5, FR-SEC-013) through [isolatedPdfEngine].
     */
    @Provides
    @SingleIn(AppScope::class)
    fun pdfEngine(container: AppContainer): PdfEngine = container.pdfEngine

    /** The PDF structure use cases: make searchable, bookmarks from headings, and the outline and page-label editors (M3 5.2). */
    @Provides
    @SingleIn(AppScope::class)
    fun pdfStructureActions(container: AppContainer): PdfStructureActions = container.pdfStructureActions

    /** The OCR text of a PDF page whose own text is unusable, for the viewer (M3 5.2, FR-OCR-008). */
    @Provides
    @SingleIn(AppScope::class)
    fun garbledPageFallback(container: AppContainer): GarbledPageFallback = container.garbledPageFallback

    /**
     * The PDF reader for files from outside the app, in the isolated parser process (phase 4.5, FR-SEC-013). [pdfEngine] sends external
     * sources here; a caller that holds a descriptor may also read through it directly. Library documents do not use it.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun isolatedPdfEngine(container: AppContainer): IsolatedPdfEngine = container.isolatedPdfEngine

    /** The view mode each PDF document was last shown in (M3 3.1, FR-VWR-002). */
    @Provides
    @SingleIn(AppScope::class)
    fun pdfViewStateRepository(container: AppContainer): PdfViewStateRepository = container.pdfViewStateRepository

    /** The signature library and the pending placements (M3 3.4, FR-SIG-002 and FR-SIG-004). */
    @Provides
    @SingleIn(AppScope::class)
    fun signatureRepository(container: AppContainer): SignatureRepository = container.signatureRepository

    /** Writes placed signatures into a PDF (M3 3.4, FR-SIG-004). */
    @Provides
    @SingleIn(AppScope::class)
    fun pdfOverlayWriter(container: AppContainer): PdfOverlayWriter = container.pdfOverlayWriter

    /** Brings a picture file in as an upright JPEG, for a signature photographed or imported (M3 3.4, FR-SIG-001). */
    @Provides
    @SingleIn(AppScope::class)
    fun imageImporter(container: AppContainer): ImageImporter = container.imageImporter

    /** Tells open viewers that a document's file was written over (M3 3.4, FR-SIG-004). */
    @Provides
    @SingleIn(AppScope::class)
    fun documentFileChanges(container: AppContainer): DocumentFileChanges = container.documentFileChanges

    /** The signature library's switches: the confirmation before use and the date-stamp format (M3 3.4, FR-SIG-002, FR-SIG-003). */
    @Provides
    @SingleIn(AppScope::class)
    fun signatureSettings(container: AppContainer): TypedSettingsStore<SignatureSettings> = container.signatureSettings

    /** The app lock's confirmation before a signature is used (M3 3.4, FR-SIG-002). */
    @Provides
    @SingleIn(AppScope::class)
    fun appLockConfirmation(container: AppContainer): AppLockConfirmation = container.appLockConfirmation

    /** Where each PDF was read, its colours and keep-awake switch (M3 3.2, FR-VWR-006). */
    @Provides
    @SingleIn(AppScope::class)
    fun pdfReadingRepository(container: AppContainer): PdfReadingRepository = container.pdfReadingRepository

    /** The PDFs other apps shared with OpenScanner (M3 3.2, FR-VWR-008). */
    @Provides
    @SingleIn(AppScope::class)
    fun externalPdfRepository(container: AppContainer): ExternalPdfRepository = container.externalPdfRepository

    /** The encrypted "My Profile" and the recent form entries (M4 4.1, FR-FRM-005). */
    @Provides
    @SingleIn(AppScope::class)
    fun fillProfileRepository(container: AppContainer): FillProfileRepository = container.fillProfileRepository

    /** The passwords remembered for protected PDFs (M3 3.2, FR-VWR-007). */
    @Provides
    @SingleIn(AppScope::class)
    fun pdfPasswordRepository(container: AppContainer): PdfPasswordRepository = container.pdfPasswordRepository

    @Provides
    @SingleIn(AppScope::class)
    fun capturePersistence(container: AppContainer): CapturePersistence = container.capturePersistence

    @Provides
    @SingleIn(AppScope::class)
    fun captureModeRegistry(container: AppContainer): CaptureModeRegistry = container.captureModes

    @Provides
    @SingleIn(AppScope::class)
    fun exportDocument(container: AppContainer): ExportDocument = container.exportDocument

    @Provides
    @SingleIn(AppScope::class)
    fun makePdfCopy(container: AppContainer): MakePdfCopy = container.makePdfCopy

    /** The PDF an automation or recipe run reads for a document: its own file, or a scan's export kept for the run (X7-011). */
    @Provides
    @SingleIn(AppScope::class)
    fun runSourcePdfs(container: AppContainer): app.openscanner.core.domain.export.RunSourcePdfs = container.runSourcePdfs

    @Provides
    @SingleIn(AppScope::class)
    fun presetRepository(container: AppContainer): PresetRepository = container.presetRepository

    @Provides
    @SingleIn(AppScope::class)
    fun importStager(container: AppContainer): ImportStager = container.importStager

    @Provides
    @SingleIn(AppScope::class)
    fun importScheduler(container: AppContainer): ImportScheduler = container.importScheduler

    /**
     * The conversion tools' seams and engines (FR-CNV-001, FR-CNV-002). Each is the container's own instance, so the
     * stager and the scheduler the import screen uses are the same ones these tools use.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun pickedFiles(container: AppContainer): PickedFiles = container.pickedFiles

    /** PDF to document's remembered check of scanned text (C4). */
    @Provides
    @SingleIn(AppScope::class)
    fun scannedTextChecks(container: AppContainer): app.openscanner.feature.convert.impl.ScannedTextChecks =
        container.scannedTextChecks

    @Provides
    @SingleIn(AppScope::class)
    fun importQueue(container: AppContainer): ImportQueue = container.importQueue

    @Provides
    @SingleIn(AppScope::class)
    fun imagesToPdf(container: AppContainer): ImagesToPdf = container.imagesToPdf

    @Provides
    @SingleIn(AppScope::class)
    fun pdfToImages(container: AppContainer): PdfToImages = container.pdfToImages

    @Provides
    @SingleIn(AppScope::class)
    fun pdfToOffice(container: AppContainer): PdfToOffice = container.pdfToOffice

    @Provides
    @SingleIn(AppScope::class)
    fun archivalImages(container: AppContainer): ArchivalImages = container.archivalImages

    @Provides
    @SingleIn(AppScope::class)
    fun comicToPdf(container: AppContainer): ComicToPdf = container.comicToPdf

    @Provides
    @SingleIn(AppScope::class)
    fun xpsToPdf(container: AppContainer): XpsToPdf = container.xpsToPdf

    @Provides
    @SingleIn(AppScope::class)
    fun flowToPdf(container: AppContainer): FlowToPdf = container.flowToPdf

    @Provides
    @SingleIn(AppScope::class)
    fun conversionWorkspace(container: AppContainer): ConversionWorkspace = container.conversionWorkspace

    /** The Tools hub's recent list and its library, for the hub's ViewModel (FR-LIB-009). */
    @Provides
    @SingleIn(AppScope::class)
    fun recentTools(container: AppContainer): RecentTools = container.recentTools

    @Provides
    @SingleIn(AppScope::class)
    fun toolDocuments(container: AppContainer): ToolDocuments = container.toolDocuments

    /** Where saved exports go and what they are called (M1 1.11-10). */
    @Provides
    @SingleIn(AppScope::class)
    fun sendToSettings(container: AppContainer): TypedSettingsStore<SendToSettings> =
        container.settingsStoreFactory.create("sendto", SendToSettings.serializer(), SendToSettings.Default)

    @Provides
    @SingleIn(AppScope::class)
    fun packDownloads(container: AppContainer): PackDownloadScheduler = container.packDownloads

    @Provides
    @SingleIn(AppScope::class)
    fun privacySettings(container: AppContainer): TypedSettingsStore<PrivacySettings> = container.privacySettings

    @Provides
    @SingleIn(AppScope::class)
    fun ocrJob(container: AppContainer): OcrJob = container.ocrJob

    @Provides
    @SingleIn(AppScope::class)
    fun documentFieldsRepository(container: AppContainer): DocumentFieldsRepository =
        container.documentFieldsRepository

    /** The expense ledger, the warranties, what was read from financial paper and the money use cases (M2 6.2). */
    @Provides
    @SingleIn(AppScope::class)
    fun expenseRepository(container: AppContainer): ExpenseRepository = container.expenseRepository

    @Provides
    @SingleIn(AppScope::class)
    fun warrantyRepository(container: AppContainer): WarrantyRepository = container.warrantyRepository

    @Provides
    @SingleIn(AppScope::class)
    fun financialReadRepository(container: AppContainer): FinancialReadRepository = container.financialReadRepository

    @Provides
    @SingleIn(AppScope::class)
    fun moneyActions(container: AppContainer): MoneyActions = container.moneyActions

    /** The folder tree, tags and the bulk organising actions (M2 2.1): the library's organise screens take these. */
    @Provides
    @SingleIn(AppScope::class)
    fun folderRepository(container: AppContainer): FolderRepository = container.folderRepository

    @Provides
    @SingleIn(AppScope::class)
    fun tagRepository(container: AppContainer): TagRepository = container.tagRepository

    /** The shelves milestone (M2 6.6): notes, links, people, the cards shelf, kits, Home tiles, storage and the kit export. */
    @Provides
    @SingleIn(AppScope::class)
    fun noteRepository(container: AppContainer): NoteRepository = container.noteRepository

    @Provides
    @SingleIn(AppScope::class)
    fun linkRepository(container: AppContainer): LinkRepository = container.linkRepository

    @Provides
    @SingleIn(AppScope::class)
    fun personRepository(container: AppContainer): PersonRepository = container.personRepository

    @Provides
    @SingleIn(AppScope::class)
    fun cardRepository(container: AppContainer): CardRepository = container.cardRepository

    @Provides
    @SingleIn(AppScope::class)
    fun kitRepository(container: AppContainer): KitRepository = container.kitRepository

    @Provides
    @SingleIn(AppScope::class)
    fun kitExporter(container: AppContainer): KitExporter = container.kitExporter

    @Provides
    @SingleIn(AppScope::class)
    fun homeTileRepository(container: AppContainer): HomeTileRepository = container.homeTileRepository

    @Provides
    @SingleIn(AppScope::class)
    fun storageRepository(container: AppContainer): StorageRepository = container.storageRepository

    /** The expiry suggestions a person's documents may be offered (M2 6.6, FR-LIB-015). */
    @Provides
    @SingleIn(AppScope::class)
    fun expiryReader(container: AppContainer): ExpiryReader = container.expiryReader

    @Provides
    @SingleIn(AppScope::class)
    fun organizeActions(container: AppContainer): OrganizeActions = container.organizeActions

    /** How the library is shown: as a grid or a list, and in what order (M2 2.1, FR-LIB-003). */
    @Provides
    @SingleIn(AppScope::class)
    fun libraryViewSettings(container: AppContainer): TypedSettingsStore<LibraryViewSettings> =
        container.libraryViewSettings

    @Provides
    @SingleIn(AppScope::class)
    fun documentViewSettings(container: AppContainer): TypedSettingsStore<DocumentViewSettings> = container.documentViewSettings

    /** How many earlier versions of each document are kept (FR-LIB-012): the History screen's setting and the sweep read it. */
    @Provides
    @SingleIn(AppScope::class)
    fun versionSettings(container: AppContainer): TypedSettingsStore<VersionSettings> = container.versionSettings

    /** The colours and widths annotate mode used last (M3 3.3, FR-ANN-005). */
    @Provides
    @SingleIn(AppScope::class)
    fun annotationStyleSettings(container: AppContainer): TypedSettingsStore<AnnotationStyleSettings> =
        container.annotationStyleSettings

    @Provides
    @SingleIn(AppScope::class)
    fun documentFieldsStage(container: AppContainer): DocumentFieldsStage = container.documentFieldsStage

    /** The values read from each document's text, with their sources; the details sheet lists them (M1 2.3-02). */
    @Provides
    @SingleIn(AppScope::class)
    fun extractedFieldRepository(container: AppContainer): ExtractedFieldRepository = container.extractedFieldRepository

    /** The review inbox's and the document screen's suggestion layer (M6 6.1): each a container accessor, made injectable. */
    @Provides
    @SingleIn(AppScope::class)
    fun suggestionRepository(container: AppContainer): SuggestionRepository = container.suggestionRepository

    @Provides
    @SingleIn(AppScope::class)
    fun suggestionActions(container: AppContainer): SuggestionActions = container.suggestionActions

    @Provides
    @SingleIn(AppScope::class)
    fun correspondentRepository(container: AppContainer): CorrespondentRepository = container.correspondentRepository

    @Provides
    @SingleIn(AppScope::class)
    fun customFieldRepository(container: AppContainer): CustomFieldRepository = container.customFieldRepository

    /** The automation rules and their log (M6 6.5, FR-WFL-001): the store the engine and the Rules screens share. */
    @Provides
    @SingleIn(AppScope::class)
    fun ruleStore(container: AppContainer): RuleStore = container.ruleRepository

    /** The documents as the rules see them: facts to read, and the few writes a rule makes. */
    @Provides
    @SingleIn(AppScope::class)
    fun ruleDocuments(container: AppContainer): RuleDocuments = container.ruleDocuments

    /**
     * The rules engine, built from the store, the documents and the send queue (through [RuleSender], which the sending feature
     * contributes). One instance: its lock is what keeps two events from interleaving.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun ruleEngine(
        store: RuleStore,
        documents: RuleDocuments,
        sender: RuleSender,
        money: AutomationMoney,
        copies: AutomationCopies,
    ): RuleEngine = RuleEngine(store = store, documents = documents, sender = sender, money = money, copies = copies)

    /** The due dates, links and page checks kept per document, read by the document screen (M6 6.3). */
    @Provides
    @SingleIn(AppScope::class)
    fun proactiveStore(container: AppContainer): ProactiveStore = container.proactiveStore

    /** The duplicates, "See also" documents and link chains of a document (M6 6.3, FR-AI-015, 016). */
    @Provides
    @SingleIn(AppScope::class)
    fun proactiveInsights(container: AppContainer): ProactiveInsights = container.proactiveInsights

    /** Sets and takes back due-date reminders, each on the person's tap (M6 6.3, NFR-AI-003). */
    @Provides
    @SingleIn(AppScope::class)
    fun reminderScheduler(container: AppContainer): ReminderScheduler = container.reminderScheduler

    @Provides
    @SingleIn(AppScope::class)
    fun pageMoves(container: AppContainer): PageMoves = container.pageMoves

    @Provides
    @SingleIn(AppScope::class)
    fun idPhotoMaker(container: AppContainer): IdPhotoMaker = container.idPhotoMaker

    @Provides
    @SingleIn(AppScope::class)
    fun ocrBackfillScheduler(container: AppContainer): OcrBackfillScheduler = container.ocrBackfillScheduler

    @Provides
    @SingleIn(AppScope::class)
    fun pageQualities(container: AppContainer): PageQualities = container.pageQualities

    @Provides
    @SingleIn(AppScope::class)
    fun documentTablesStage(container: AppContainer): DocumentTablesStage = container.documentTablesStage

    @Provides
    @SingleIn(AppScope::class)
    fun tierPolicy(container: AppContainer): TierPolicy = container.tierPolicy

    @Provides
    @SingleIn(AppScope::class)
    fun diagnostics(container: AppContainer): DiagnosticsProvider = container.diagnostics

    @Provides
    @SingleIn(AppScope::class)
    fun evidenceService(container: AppContainer): EvidenceService = container.evidenceService

    @Provides
    @SingleIn(AppScope::class)
    fun evidenceCapture(container: AppContainer): EvidenceCapture = container.evidenceCapture

    @Provides
    @SingleIn(AppScope::class)
    fun textGrabber(container: AppContainer): TextGrabber = container.textGrabber

    @Provides
    @SingleIn(AppScope::class)
    fun barcodeDecoder(container: AppContainer): BarcodeDecoder = container.barcodeDecoder

    /**
     * The thorough reader, for the split at separator sheets, which reads stored pages (A1c-026). Qualified, because the live
     * reader above is already bound without a qualifier, and Metro refuses two unqualified bindings of one type.
     */
    @Provides
    @SingleIn(AppScope::class)
    @Named("thoroughBarcodes")
    fun thoroughBarcodeDecoder(container: AppContainer): BarcodeDecoder = container.thoroughBarcodeDecoder

    @Provides
    @SingleIn(AppScope::class)
    fun barcodeHistory(container: AppContainer): BarcodeHistory = container.barcodeHistory

    @Provides
    @SingleIn(AppScope::class)
    fun sheetComposer(container: AppContainer): SheetComposer = container.sheetComposer

    @Provides
    @SingleIn(AppScope::class)
    fun filterSwatches(container: AppContainer): FilterSwatches = container.filterSwatches

    @Provides
    @SingleIn(AppScope::class)
    fun pageRenderer(container: AppContainer): PageRenderer = container.pageRenderer

    @Provides
    @SingleIn(AppScope::class)
    fun detectorRegistry(container: AppContainer): DetectorRegistry = container.detectorRegistry

    @Provides
    @SingleIn(AppScope::class)
    fun searchProvider(container: AppContainer): SearchProvider = container.searchProvider

    @Provides
    @SingleIn(AppScope::class)
    fun naturalSearch(container: AppContainer): NaturalSearch = container.naturalSearch

    @Provides
    @SingleIn(AppScope::class)
    fun smartFolders(container: AppContainer): SmartFolders = container.smartFolders

    @Provides
    @SingleIn(AppScope::class)
    fun filterRegistry(container: AppContainer): FilterRegistry = container.filterRegistry

    /**
     * The filters the review screen offers, bound as the list rather than as the registry.
     *
     * `EditorEntries` takes `List<FilterSpec>`, and **Metro cannot build a `List` from a single binding** —
     * a `List` parameter is a multibinding, and this is not one: the container holds one registry whose
     * `all` is the list. Binding the list directly is what the caller wants, and it keeps the `@Provides`
     * methods here from needing a qualifier to tell "the registry" from "its contents".
     */
    @Provides
    @SingleIn(AppScope::class)
    fun filterSpecs(container: AppContainer): List<FilterSpec> = container.filterRegistry.all

    /**
     * The settings sections the Settings screen renders.
     *
     * Bound here rather than assembled inside `SettingsEntries`, because the list is the shell's business:
     * `settingsSections` takes the whole container, so it cannot live in a feature module that is not
     * allowed to know the other features. The order the sections appear in is still `SettingsSection.order`.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun settingsSections(container: AppContainer): List<SettingsSection> =
        settingsSectionsOf(container)

    /**
     * What the ViewModels migrated in 1.1-19 step 5 need, added together because they arrived together.
     *
     * Each is a container accessor being made injectable, exactly as the navigation installers' bindings
     * were — the container still creates them and the graph only names them, so there is no second source
     * of truth. `@SingleIn(AppScope::class)` for the reason the block above gives: an unscoped `@Provides`
     * returns a new value per injection, and a second `DocumentRepository` or `AppDispatchers` would be a
     * silent behavioural change rather than a compile error.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun dispatchers(container: AppContainer): AppDispatchers = container.dispatchers

    @Provides
    @SingleIn(AppScope::class)
    fun settingsStoreFactory(container: AppContainer): SettingsStoreFactory = container.settingsStoreFactory

    @Provides
    @SingleIn(AppScope::class)
    fun languagePacks(container: AppContainer): LanguagePackManager = container.languagePacks

    @Provides
    @SingleIn(AppScope::class)
    fun egressAuditLog(container: AppContainer): EgressAuditLog = container.egressAuditLog

    /**
     * The app lock (FR-SEC-004): the lock screen's ViewModel and the settings section both ask the graph for it.
     *
     * `@SingleIn` for the reason every block above gives: a second controller would hold a second copy of the lock state, and
     * one screen could show the app open while another showed it locked.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun appLockController(container: AppContainer): AppLockController = container.appLockController

    /**
     * The app lock as the rest of the app sees it (FR-SEC-004). A feature that guards an item behind the lock, such as a sensitive card
     * (M2 6.6), takes this interface, so it can ask whether a lock is set up and lock the app; it never reaches the controller itself.
     * It is the same instance as [appLockController], so there is still one copy of the lock state.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun appLock(controller: AppLockController): AppLock = controller

    /** The clock the lock reads. A value with no state, so it is the device's own clock every time. */
    @Provides
    @SingleIn(AppScope::class)
    fun lockClock(): LockClock = SystemLockClock

    /**
     * The consent sink `PrivacyViewModel` calls, as a qualified function type.
     *
     * **A qualifier is required, not tidiness.** Metro keys bindings by type, and every
     * `(X) -> Unit` is the same type to a resolver — so an unqualified function binding would collide
     * with the next one this graph ever needs, and the failure would name a type rather than the two
     * callbacks that clashed. `@Named` is the smallest qualifier that says which one this is.
     *
     * A function type rather than the container: the ViewModel's job is to *report* a consent change, and
     * handing it the container would give it a way to change anything else.
     */
    @Provides
    @SingleIn(AppScope::class)
    @Named("egressConsentSink")
    fun consentSink(container: AppContainer): (EgressConsent) -> Unit =
        { consent -> container.setEgressConsent(consent) }

    /**
     * The consent write that says whether it was kept (X7-010): a screen that changes consent injects this and shows "Could not save"
     * on false, rather than the fire-and-forget [consentSink]. Its own type, so it needs no qualifier.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun consentWriter(container: AppContainer): app.openscanner.core.security.EgressConsentWriter = container.egressConsentWriter

    /**
     * The filename template the share sheet previews (FR-PDF-005).
     *
     * Bound rather than passed in, so the sheet's signature carries only the document id and the graph
     * owns the value. **Qualified**, because Metro refuses a second unqualified `String` binding and the
     * failure would name a type rather than the two values that clashed.
     */
    @Provides
    @SingleIn(AppScope::class)
    @Named("filenameTemplate")
    fun filenameTemplate(): String = FilenameTemplate.DEFAULT

    /**
     * `DocumentActions`, reached through the graph rather than through the container.
     *
     * **This is an accessor, not a fourth source.** `@Provides fun documentActions(container)` above is the
     * binding; this property asks the graph for it, and Metro generates a field. It exists for
     * `WorkerRegistry`'s resolver, which should read a dependency *from the graph* — that is what makes the
     * registry graph-aware rather than a second global, which is what 1.1-17 replaced.
     */
    val documentActionsAccessor: DocumentActions

    /** The document pipeline, for the pipeline worker's resolver (the same reasoning as above). */
    val documentPipelineAccessor: DocumentPipeline

    /** The rules engine, for the document pipeline's finish hook and the scheduled-rules worker (the same reasoning as above). */
    val ruleEngineAccessor: RuleEngine

    /** The language pack manager, for the pack download worker's resolver (the same reasoning as above). */
    val languagePacksAccessor: LanguagePackManager

    // Phase 2.4 (Send): the application context a destination reads resources and the content resolver from, the upload
    // queue's storage, the egress-logged HTTP helper and the sign-in vault. Destinations themselves are contributed to
    // `Set<UploadDestination>` and `Set<IntentDestination>` by their own modules (ADR-0014), so they are not listed here.
    @Provides
    @SingleIn(AppScope::class)
    fun applicationContext(container: AppContainer): Context = container.androidContext

    @Provides
    @SingleIn(AppScope::class)
    fun uploadQueue(container: AppContainer): UploadQueueRepository = container.uploadQueue

    @Provides
    @SingleIn(AppScope::class)
    fun egressHttp(container: AppContainer): EgressHttp = container.egressHttp

    @Provides
    @SingleIn(AppScope::class)
    fun secretVault(container: AppContainer): SecretVault = container.secretVault

    /** The send queue, read by the upload worker and by the screens that start or cancel sends (phase 2.4). */
    val sendQueueAccessor: SendQueue

    /**
     * The upload destinations, so the app can finish a connection that a consent browser handed back (FR-SND-006, FR-SND-009).
     * The destinations are bound by their own modules, so this set is what the app's own wiring asks for.
     */
    val uploadDestinationsAccessor: Set<UploadDestination>

    /** The destination profiles (M7 7.1, FR-SND-008). */
    @Provides
    @SingleIn(AppScope::class)
    fun destinationProfiles(container: AppContainer): DestinationProfileRepository = container.destinationProfiles

    /**
     * Which destinations may be used: the organisation's managed configuration and, in the offline build, only the ones that never
     * use the network (M7 7.6, D6). A profile id passes here; the queue resolves it and asks again for its destination.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun destinationPolicy(container: AppContainer): DestinationPolicy = DestinationPolicy { id ->
        DestinationIds.profileIdOf(id) != null || container.enterprisePolicy.value.allowsDestination(id)
    }

    /** The policy the organisation and this build set, for the screens that show or obey it (M7 7.6). */
    @Provides
    @SingleIn(AppScope::class)
    fun enterprisePolicy(container: AppContainer): StateFlow<EnterprisePolicy> = container.enterprisePolicy

    /** Whether Wi-Fi transfer to a computer may run: not in the offline build, and not when the organisation turned it off (M7 7.4, 7.6). */
    @Provides
    @SingleIn(AppScope::class)
    fun transferPolicy(container: AppContainer): TransferPolicy = TransferPolicy { container.enterprisePolicy.value.wifiTransferAllowed }

    /** A debug build's transfer server also listens on loopback, so `adb forward` reaches it on an emulator (M7 7.4). */
    @Provides
    @SingleIn(AppScope::class)
    fun transferDebugLoopback(): TransferDebugLoopback = TransferDebugLoopback { BuildConfig.DEBUG }

    /** The send settings, for the organisation's default "email to myself" address at start (M7 7.6). */
    val sendToSettingsAccessor: TypedSettingsStore<SendToSettings>

    /** The share sheet's recent apps, recorded from this app's own shares (R.9, D8). */
    val recentShares: RecentShareControl

    /** The database, for the backup that copies it consistently (M7 7.3, FR-SND-013). */
    @Provides
    @SingleIn(AppScope::class)
    fun openScannerDatabase(container: AppContainer): OpenScannerDatabase = container.database

    /** The scheduled backup, for its worker's resolver (M7 7.3). */
    val scheduledBackupAccessor: ScheduledBackup

    /** The automation API's settings (M7 7.5, FR-WFL-004). */
    @Provides
    @SingleIn(AppScope::class)
    fun automationSettings(container: AppContainer): TypedSettingsStore<AutomationSettings> = container.automationSettings

    /** What automation commands run through, for the receivers and the scan activity (M7 7.5). */
    val automationService: AutomationService

    /** The library as the Files app's provider reads it (M7 7.5, FR-INT-003). */
    val libraryReadService: LibraryReadService

    /** The platform search index of the library (M7 7.5, FR-INT-006). */
    val libraryAppSearch: LibraryAppSearch

    /**
     * Every recipe step a feature contributes (phase 5.5, FR-WFL-003). A feature adds a step with `@ContributesIntoSet`, and the registry
     * below takes it up with the built-in steps, so no list here names a step.
     */
    @Multibinds(allowEmpty = true)
    val recipeStepExecutors: Set<RecipeStepExecutor>

    /** The engine that runs a recipe batch, read by the batch worker (phase 5.5). */
    val recipeEngineAccessor: RecipeEngine

    /** The steps the app knows, by type: the built-in steps and the contributed ones. */
    @Provides
    @SingleIn(AppScope::class)
    fun recipeStepRegistry(container: AppContainer, contributed: Set<RecipeStepExecutor>): RecipeStepRegistry =
        RecipeStepRegistry(container.builtinRecipeSteps + contributed)

    @Provides
    @SingleIn(AppScope::class)
    fun recipeEngine(container: AppContainer, registry: RecipeStepRegistry): RecipeEngine = container.newRecipeEngine(registry)

    @Provides
    @SingleIn(AppScope::class)
    fun recipeLibrary(container: AppContainer, registry: RecipeStepRegistry): RecipeLibrary = container.newRecipeLibrary(registry)

    /** The runs as the recipe list and the run screen read them (phase 5.5). */
    @Provides
    @SingleIn(AppScope::class)
    fun recipeRunHistory(container: AppContainer, registry: RecipeStepRegistry): RecipeRunHistory =
        container.newRecipeRunHistory(registry)

    /** How the recipe screens start a batch: recorded, queued to the worker, or continued with a password (phase 5.5). */
    @Provides
    @SingleIn(AppScope::class)
    fun recipeRunHost(container: AppContainer, engine: RecipeEngine): RecipeRunHost =
        WorkRecipeRunHost(container.androidContext, engine, container.applicationScope)

    /** The one versioning service: the History screen lists, restores and deletes versions through it (phase 5.5, FR-LIB-012). */
    @Provides
    @SingleIn(AppScope::class)
    fun documentVersions(container: AppContainer): DocumentVersions = container.documentVersions

    /** The PDF editor: a restore reads a version's page count through it, and the recipe previews read pages (phase 5.5). */
    @Provides
    @SingleIn(AppScope::class)
    fun pdfEditor(container: AppContainer): PdfEditor = container.pdfEditor

    /** The page renderer the History preview draws a version's first page with (phase 5.5, FR-LIB-012). */
    @Provides
    @SingleIn(AppScope::class)
    fun documentRasterizer(container: AppContainer): DocumentRasterizer = container.documentRasterizer

    /** Starts auto-export, from the application's start-up (phase 2.4, FR-SND-003). */
    val autoExportAccessor: AutoExportCoordinator

    /**
     * How the graph is built.
     *
     * The first version of this graph had no factory, because it had no inputs. It has one now that
     * [navigator] takes the container: **Metro resolves a `@Provides` method's parameters from the graph,
     * so a binding that depends on [AppContainer] makes the container an input to the graph itself.** A
     * create-call with no factory would have nothing to pass it.
     *
     * The parameter is `@Provides` rather than `@Includes`: the container is a plain object being handed
     * over, not a container of bindings for Metro to read. Its accessors become bindings one at a time,
     * through the methods above, which is what keeps this migration reviewable.
     */
    @DependencyGraph.Factory
    fun interface Factory {
        fun create(@Provides container: AppContainer): AppGraph
    }
}

/**
 * Builds the graph.
 *
 * **Called lazily and never eagerly in `Application.onCreate`**, per ADR-0008: the graph is created when
 * something first needs it, which keeps its cost off the cold-start path (NFR-PERF-001). `OpenScannerShell`
 * builds it on the path that installs destinations, so a process that never reaches a screen never builds a
 * graph at all.
 *
 * **`createGraphFactory`, not `createGraph`** — and this is the second attempt at it in this task. 1.1-19's
 * first pass found `createGraphFactory` unresolvable from this module while the graph took no inputs, and
 * used `createGraph` instead. With a real factory the resolver works, which is the useful half of the
 * finding: the earlier failure was about a graph that needed no factory, not about the intrinsic.
 *
 * ## A binding this graph deliberately does not have
 *
 * The first version provided an application `CoroutineScope`, on the reasoning that [AppContainer] has one
 * and the graph would need it as bindings moved. **It was removed, and the reason is the point:** nothing
 * consumed it, so it was unverifiable — and a `CoroutineScope(SupervisorJob() + Dispatchers.Default)`
 * created lazily inside a Robolectric test is a scope nobody cancels, which is the shape of a leak that
 * surfaces later as an unrelated flake.
 *
 * It goes back when something needs it, with the test that needs it. A binding added ahead of its consumer
 * cannot be shown to be correct, and this phase has already paid three times for a thing that looked wired
 * and was not.
 */
fun createAppGraph(container: AppContainer): AppGraph =
    createGraphFactory<AppGraph.Factory>().create(container = container)
