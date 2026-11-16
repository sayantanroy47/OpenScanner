// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.storage.StorageRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.model.StorageBreakdown
import app.openscanner.core.navigation.AllToolsRoute
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.DoMoreOffer
import app.openscanner.core.navigation.DocumentHistoryRoute
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.EditorRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.IdPhotoRoute
import app.openscanner.core.navigation.ImportRoute
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.NavScoped
import app.openscanner.core.navigation.NotesRoute
import app.openscanner.core.navigation.PageViewerRoute
import app.openscanner.core.navigation.PdfCopyRoute
import app.openscanner.core.navigation.SettingsGroupRoute
import app.openscanner.core.navigation.ShareRoute
import app.openscanner.core.navigation.TableRoute
import app.openscanner.core.navigation.VerifyRoute
import app.openscanner.core.navigation.ViewerRoute
import app.openscanner.core.navigation.detailPaneMetadata
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsFileDropTarget
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.feature.document.impl.evidence.VerifyScreen
import app.openscanner.feature.document.impl.pdfcopy.PdfCopyScreen
import app.openscanner.feature.document.impl.table.TableScreen
import app.openscanner.feature.document.impl.viewer.PageViewerScreen
import app.openscanner.feature.viewer.api.pdfViewerRouteFor
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.launch

/**
 * The document destination (ADR-0014).
 *
 * The route carries the id, because "which document" is a navigation argument rather than app state.
 * Everything else arrives through the constructor, so `app` is still the only module that knows this
 * feature exists.
 *
 * ## It went from four constructor parameters to one (1.1-19 step 5)
 *
 * It used to take a `DocumentSession`, a `DocumentRepository` and a `DocumentActions` and pass all three
 * to the screen. The screen's ViewModel is injected now, and the id travels in `CreationExtras`, so the
 * **only** thing a navigation installer needs is the navigator. That is the clearest measure of what the
 * migration bought: a class whose job is navigation now contains navigation and nothing else.
 *
 * ## `Edit` reaches the editor through the navigation module, not through the feature (1.2-07)
 *
 * The board's document screen has an `Edit` action and the editor is another feature's module. `EditorRoute`
 * comes from `core:navigation`, and the destination is installed by `feature:editor:impl` — so this module
 * depends on **neither** the editor's implementation nor its `api`, and it does not need to. Navigation types
 * live in the shared module precisely so two features can point at each other without knowing each other, and
 * `checkModuleGraph` would have refused the alternative.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class DocumentEntries(
    private val navigator: AppNavigator,
    private val documents: DocumentRepository,
    private val storage: StorageRepository,
    private val toolMenu: DocumentToolMenu,
    /** The layout the person last chose for the pages, remembered per install (Milestone R D9). */
    private val viewStore: DocumentViewStore,
    /** The library's folder move, for the overflow's Move to folder (Milestone R, R.fix1). */
    private val documentFolders: DocumentFolders,
) : EntryInstaller {
    override val order: Int = 150

    override fun EntryProviderScope<NavKey>.install() {
        // The detail pane beside the library on a wide window (FR-UX-008); a full screen on a phone, as before.
        entry<DocumentRoute>(metadata = detailPaneMetadata()) { route ->
            // A PDF document has no pages to show here: it is read in the viewer, which replaces this screen (M3 3.1).
            OpenScanOrPdf(
                documentId = DocumentId(route.documentId),
                documents = documents,
                onPdf = { viewer -> navigator.replaceTop(viewer) },
            ) {
                // Scoped so the library card's cover can land on the first page (idea board 25).
                NavScoped {
                    // A PDF or picture dropped on the open document is inserted into it, as "Insert from file" does (FR-UX-014).
                    OsFileDropTarget(
                        onDrop = { uris ->
                            navigator.goTo(ImportRoute(target = route.documentId, dropped = uris.map(Uri::toString)))
                        },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        DocumentScreenHost(
                            documentId = DocumentId(route.documentId),
                            documents = documents,
                            // Back, not "go to the library": pushing the library on top left the stack growing on every visit.
                            onBack = { if (!navigator.back()) navigator.replaceAll(LibraryRoute) },
                            onShare = { navigator.goTo(ShareRoute(route.documentId)) },
                            // The page id is the *screen's* to supply — it is the one that knows which page the user is
                            // looking at — so this lambda receives it rather than inventing one.
                            onEdit = { pageId -> navigator.goTo(EditorRoute(route.documentId, pageId)) },
                            onReadText = { pageId -> navigator.goTo(PageViewerRoute(route.documentId, pageId)) },
                            onInsertFile = { navigator.goTo(ImportRoute(target = route.documentId)) },
                            onMakeIdPhoto = { pageId -> navigator.goTo(IdPhotoRoute(route.documentId, pageId)) },
                            onOpenTable = { pageId -> navigator.goTo(TableRoute(route.documentId, pageId)) },
                            onVerify = { navigator.goTo(VerifyRoute(route.documentId)) },
                            onAddPages = { navigator.goTo(CameraRoute(documentId = route.documentId)) },
                            onOpenNotes = { id -> navigator.goTo(NotesRoute(id.value)) },
                            breakdownOf = { id -> storage.breakdownOf(id) },
                            // Another document from the see-also and linked lists opens as a document of its own (M6 6.3).
                            onOpenDocument = { id -> navigator.goTo(DocumentRoute(id)) },
                            toolMenu = toolMenu,
                            viewStore = viewStore,
                            documentFolders = documentFolders,
                            onOpenTool = { destination -> navigator.goTo(destination) },
                            // The full list of tools, from the Do more sheet (Milestone R D2, R6's route).
                            onAllTools = { navigator.goTo(AllToolsRoute(route.documentId)) },
                            // The versions, from Advanced in the Details tab.
                            onOpenVersions = { id -> navigator.goTo(DocumentHistoryRoute(id.value)) },
                            // Search in the document opens the page viewer on the matches, from the page the person is on.
                            onSearch = { pageId, query -> navigator.goTo(PageViewerRoute(route.documentId, pageId, query)) },
                            // The Scanning and text room, at the reading languages row, for a page in a language this phone has no
                            // reading for (round 4, O2); Back returns to the document.
                            onOpenLanguages = {
                                navigator.goTo(
                                    SettingsGroupRoute(groupId = SettingsGroup.SCANNING.name, highlightEntryId = LANGUAGES_ENTRY),
                                )
                            },
                        )
                    }
                }
            }
        }
        // A PDF tool chosen for a scan asks for a PDF copy first, then opens on the copy in place of this step.
        entry<PdfCopyRoute> { route ->
            PdfCopyScreen(
                route = route,
                onBack = { navigator.back() },
                onOpen = { next -> navigator.replaceTop(next) },
            )
        }
        entry<VerifyRoute> { route ->
            VerifyScreen(
                documentId = DocumentId(route.documentId),
                onBack = { if (!navigator.back()) navigator.replaceAll(DocumentRoute(route.documentId)) },
                onShare = { navigator.goTo(ShareRoute(route.documentId)) },
            )
        }
        entry<TableRoute> { route ->
            TableScreen(
                documentId = DocumentId(route.documentId),
                pageId = PageId(route.pageId),
                onBack = { if (!navigator.back()) navigator.replaceAll(DocumentRoute(route.documentId)) },
                onShare = { navigator.goTo(ShareRoute(route.documentId, pageId = route.pageId)) },
            )
        }
        entry<PageViewerRoute> { route ->
            PageViewerScreen(
                documentId = DocumentId(route.documentId),
                startPageId = PageId(route.pageId),
                query = route.query,
                onBack = { navigator.back() },
                onOpenLanguages = {
                    navigator.goTo(SettingsGroupRoute(groupId = SettingsGroup.SCANNING.name, highlightEntryId = LANGUAGES_ENTRY))
                },
            )
        }
    }
}

/**
 * Shows [content] for a scan, and hands a PDF document to the viewer instead (M3 3.1, FR-CAP-012).
 *
 * The check reads the document's kind once it is loaded; a PDF document's route is replaced, so Back from the viewer goes to
 * whatever came before this screen, as it would have from the document screen.
 */
@Composable
private fun OpenScanOrPdf(
    documentId: DocumentId,
    documents: DocumentRepository,
    onPdf: (ViewerRoute) -> Unit,
    content: @Composable () -> Unit,
) {
    val document by documents.observeDocument(documentId).collectAsStateWithLifecycle(initialValue = null)
    val viewer = document?.let(::pdfViewerRouteFor)
    LaunchedEffect(viewer) {
        if (viewer != null) onPdf(viewer)
    }
    if (viewer == null) content()
}

/** A named composable for the entry, so the `entry {}` lambda stays a one-liner. */
@Composable
private fun DocumentScreenHost(
    documentId: DocumentId,
    documents: DocumentRepository,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onEdit: (String) -> Unit,
    onReadText: (String) -> Unit,
    onInsertFile: () -> Unit,
    onMakeIdPhoto: (String) -> Unit,
    onOpenTable: (String) -> Unit,
    onVerify: () -> Unit,
    onAddPages: () -> Unit,
    onOpenNotes: (DocumentId) -> Unit,
    breakdownOf: suspend (DocumentId) -> StorageBreakdown,
    onOpenDocument: (String) -> Unit,
    toolMenu: DocumentToolMenu,
    viewStore: DocumentViewStore,
    documentFolders: DocumentFolders,
    onOpenTool: (NavKey) -> Unit,
    onAllTools: () -> Unit,
    onOpenVersions: (DocumentId) -> Unit,
    onSearch: (pageId: String, query: String) -> Unit,
    onOpenLanguages: () -> Unit,
) {
    // What "Do more" offers for this document: the top tools, the rest and the advanced ones (R6's seam). The pipeline sets a scan's type
    // after the screen has opened on it, and the offer depends on the type, so it is worked out again whenever the document changes.
    val liveDocument by documents.observeDocument(documentId).collectAsStateWithLifecycle(initialValue = null)
    val doMore by produceState<DoMoreOffer?>(initialValue = null, documentId, toolMenu, liveDocument) {
        value = toolMenu.doMoreFor(documentId)
    }
    // The layout the person last chose, so the screen opens the way they left it (Milestone R D9).
    val layout by viewStore.layout.collectAsStateWithLifecycle(initialValue = viewStore.latest)
    val scope = rememberCoroutineScope()
    DocumentScreen(
        documentId = documentId,
        onBack = onBack,
        onShare = onShare,
        onEdit = onEdit,
        onReadText = onReadText,
        onInsertFile = onInsertFile,
        onMakeIdPhoto = onMakeIdPhoto,
        onOpenTable = onOpenTable,
        onVerify = onVerify,
        onAddPages = onAddPages,
        onOpenNotes = onOpenNotes,
        breakdownOf = breakdownOf,
        onOpenDocument = onOpenDocument,
        undoHost = LocalUndoHost.current,
        documentFolders = documentFolders,
        doMore = doMore,
        onOpenTool = onOpenTool,
        onAllTools = onAllTools,
        onOpenVersions = onOpenVersions,
        onSearch = onSearch,
        layout = layout,
        onLayoutChange = { next -> scope.launch { viewStore.setLayout(next) } },
        onOpenLanguages = onOpenLanguages,
    )
}

/** The reading languages row of the Recognition section (settings/RecognitionSection), which the room highlights. */
private const val LANGUAGES_ENTRY = "recognition.languages"
