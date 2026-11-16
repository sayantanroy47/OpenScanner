// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.document.isPdfIndexId
import app.openscanner.core.data.document.pdfIndexDocument
import app.openscanner.core.data.document.pdfIndexPage
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.home.HomeTileRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.search.NaturalSearch
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.domain.search.SmartFolders
import app.openscanner.core.domain.search.Timeline
import app.openscanner.core.domain.search.TimelineMonth
import app.openscanner.core.model.HomeTileKind
import app.openscanner.core.model.PageId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.PageViewerRoute
import app.openscanner.core.navigation.SearchRoute
import app.openscanner.core.navigation.ShelfRoute
import app.openscanner.core.navigation.SmartFolderRoute
import app.openscanner.core.navigation.TimelineRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ViewerRoute
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osScreenViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.ZoneId

/**
 * The search destination (ADR-0014).
 *
 * Opening a result goes to the page that matched, in the page viewer, with the query: the viewer marks the words that
 * matched (M1 1.10-06). The rest of the document is a swipe away, and Back returns to the results.
 *
 * ## Why this one builds its ViewModel by hand while six others moved to the graph (1.1-19 step 5)
 *
 * `SearchViewModel` takes two **functions it calls but does not own** — `onDelete` (trash a document) and
 * `onOpen` (navigate to one) — and its own KDoc says that is deliberate: depending on the whole
 * `DocumentActions` would drag a repository and a file store into every test of a debounce. Both functions
 * close over *this* entry's navigator, so the dependency is the route rather than the application and there
 * is nothing for a graph to bind.
 *
 * Moving it would mean `@Named` bindings for two function types, existing to serve one screen. That is more
 * indirection than the two lambdas it would replace, so this stays hand-built and the decision is recorded
 * here rather than left to look like an oversight. `SearchScreen` still takes its ViewModel, which is also
 * what makes its screenshot lane possible with a fake DAO and no graph at all.
 *
 * ## Smart folders from Home (M2 6.6, FR-UX-013)
 *
 * [SmartFolderRoute] is the search screen with one folder already run. It is the same screen and the same ViewModel, keyed by the folder,
 * so the folder opens as the search does and Back returns to the search. The pin chip beside the folder reads the Home tiles, so it shows
 * the state the Home row shows.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class SearchEntries(
    private val navigator: AppNavigator,
    private val searchProvider: SearchProvider,
    private val naturalSearch: NaturalSearch,
    private val smartFolders: SmartFolders,
    private val actions: DocumentActions,
    private val repository: DocumentRepository,
    private val folderRepository: FolderRepository,
    private val tagRepository: TagRepository,
    private val homeTiles: HomeTileRepository,
    /** The questions the person opened a result for, for Find's Recent searches row (Milestone R, N2). */
    private val recentSearches: RecentSearches,
    /** Every tool the Tools hub lists: Find matches the typed words against them (Milestone R, N2). */
    private val toolDescriptors: Set<ToolDescriptor>,
    /** The settings sections, which Find matches against their names and search words (Milestone R, N2). */
    private val settingsSections: List<SettingsSection>,
) : EntryInstaller {
    override val order: Int = 40

    override fun EntryProviderScope<NavKey>.install() {
        // Find is the Search tab (Milestone R, N2): the same screen as before, with no back arrow and the sections under the field.
        entry<SearchRoute> {
            SearchEntryScreen(openSmartFolderId = null, topLevel = true)
        }
        entry<SmartFolderRoute> { route ->
            SearchEntryScreen(openSmartFolderId = route.folderId, topLevel = false)
        }
    }

    /**
     * The search screen for one entry. The ViewModel is built the way it always was (see the class's KDoc), keyed by the folder it opens,
     * so the search and each smart folder keep their own state.
     *
     * Built through the helper rather than as `SearchScreen(viewModel = SearchViewModel(...))`, and that is not cosmetic: **lint's
     * `ViewModelConstructorInComposable` fails the build on a `ViewModel(...)` inside a composable**, because one built that way is
     * recreated on every recomposition instead of surviving in the `ViewModelStore`. The helper hands it to `viewModel(factory =)`,
     * which caches it. `CameraScreen` uses the same helper for the same reason.
     */
    @Composable
    private fun SearchEntryScreen(openSmartFolderId: String?, topLevel: Boolean) {
        val viewModel = osScreenViewModel(key = "search-${openSmartFolderId.orEmpty()}") {
            SearchViewModel(
                searchProvider = searchProvider,
                search = naturalSearch,
                smartFolders = smartFolders.observe(),
                // The repository maps the library's rows on the default dispatcher: this runs on every change, and not on Main.
                libraryChanges = repository.observeLibraryChanges(),
                onSaveFolder = { name, query -> smartFolders.save(name, query) },
                onRemoveFolder = { id -> smartFolders.delete(id) },
                // The live documents, so a result trashed elsewhere leaves the list (R09c-007).
                liveDocumentIds = { repository.observeLive().first().mapTo(HashSet()) { it.id.value } },
                onDelete = { documentId -> actions.trash(documentId) },
                onRestore = { documentId -> actions.restore(documentId) },
                onOpen = { documentId, pageId, query ->
                    // The question is a recent search once the person opens one of its results (a half-typed word never is).
                    recentSearches.remember(query)
                    navigator.goTo(hitRoute(documentId, pageId, query))
                },
                // The filter chips: the tags and folders as the library keeps them, and the documents a choice narrows to.
                catalog = combine(tagRepository.observeAll(), folderRepository.observeAll()) { tags, folders ->
                    SearchCatalog(tags, folders)
                },
                documentsIn = { folders, tag -> repository.documentIdsIn(folders, tag) },
                folderAndDescendants = { folder -> folderRepository.folderAndDescendants(folder) },
            )
        }
        // Find's By month tiles: the three newest months with documents, read from the live library.
        // The months are grouped on the default dispatcher, so a change to the library is not grouped on the main thread in composition.
        val months by remember(repository) {
            repository.observeLive()
                .map { Timeline.byMonth(it, ZoneId.systemDefault()).take(FIND_MONTHS) }
                .flowOn(Dispatchers.Default)
        }.collectAsStateWithLifecycle(initialValue = emptyList<TimelineMonth>())
        val recent by recentSearches.queries.collectAsStateWithLifecycle()
        // The tools and settings Find can open, as the typed words are matched against them (N2).
        val context = LocalContext.current
        // A section's title is read in composition (it is a composable). The candidates are built once per change of those labels, not on
        // every recomposition, so the strings are not looked up again for each keystroke.
        val sectionLabels = settingsSections.map { it.title() to it.subtitle() }
        val actionCandidates = remember(context, toolDescriptors, settingsSections, sectionLabels) {
            val namedSections = settingsSections.zip(sectionLabels) { section, (title, subtitle) -> Triple(section, title, subtitle) }
            findActionCandidates(context, toolDescriptors, namedSections, navigator)
        }
        // The Home tile state for the folder open on this screen, so its pin chip reads what the Home row reads.
        // Remembered: a flow built on each recomposition restarts its database read every time this screen is drawn again.
        val tiles by remember(homeTiles) { homeTiles.observeTiles() }.collectAsStateWithLifecycle(initialValue = emptyList())
        val scope = rememberCoroutineScope()
        val pinned = openSmartFolderId != null && tiles.any { it.kind == HomeTileKind.SMART && it.targetId == openSmartFolderId }
        SearchScreen(
            viewModel = viewModel,
            onBack = { navigator.back() },
            onOpenTimeline = { navigator.goTo(TimelineRoute) },
            pageInfo = { pageId ->
                if (isPdfIndexId(pageId)) {
                    // A PDF document's hit is one of its own rows: its card picture stands for it, with the page the words are on (the
                    // title row is page 1, named only when the document has more than one).
                    val page = pdfIndexPage(pageId)
                    repository.document(pdfIndexDocument(pageId))?.let {
                        PageInfo(thumbPath = it.coverThumbPath, number = if (page > 0 || it.pageCount > 1) page + 1 else null)
                    }
                } else {
                    repository.page(PageId(pageId))?.let {
                        PageInfo(thumbPath = it.thumbPath, number = it.index + 1)
                    }
                }
            },
            topLevel = topLevel,
            onOpenShelf = { navigator.goTo(ShelfRoute) },
            months = months,
            recentSearches = recent,
            onRecentSearch = { query -> viewModel.onAction(SearchAction.SetQuery(query)) },
            onForgetRecent = { recentSearches.forgetAll() },
            actionCandidates = actionCandidates,
            openSmartFolderId = openSmartFolderId,
            smartPin = openSmartFolderId?.let { id ->
                SmartPin(
                    pinned = pinned,
                    onToggle = {
                        scope.launch {
                            if (pinned) {
                                homeTiles.unpin(HomeTileKind.SMART, id)
                            } else {
                                homeTiles.pin(HomeTileKind.SMART, id)
                            }
                        }
                    },
                )
            },
        )
    }
}

/**
 * The route a search hit opens (DT2-024). A PDF's own rows are its title row, which holds page 1, and a later page's row; the viewer opens
 * on that page with the words marked. Page 1 is index 0, so it is passed as 0 and not left null: null means "where the viewer would",
 * which opened a two-page PDF on page 2 for a hit on page 1. A scan's page opens the page viewer.
 */
internal fun hitRoute(documentId: String, pageId: String, query: String): NavKey =
    if (isPdfIndexId(pageId)) {
        ViewerRoute(documentId, page = pdfIndexPage(pageId), query = query)
    } else {
        PageViewerRoute(documentId, pageId, query)
    }
