// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.document.isPdfIndexId
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.home.HomeTileRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.search.NaturalSearch
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.domain.search.SmartFolders
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.HomeTileKind
import app.openscanner.core.model.PageId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.PageViewerRoute
import app.openscanner.core.navigation.SearchRoute
import app.openscanner.core.navigation.SmartFolderRoute
import app.openscanner.core.navigation.TimelineRoute
import app.openscanner.core.ui.osScreenViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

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
) : EntryInstaller {
    override val order: Int = 40

    override fun EntryProviderScope<NavKey>.install() {
        entry<SearchRoute> {
            SearchEntryScreen(openSmartFolderId = null)
        }
        entry<SmartFolderRoute> { route ->
            SearchEntryScreen(openSmartFolderId = route.folderId)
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
    private fun SearchEntryScreen(openSmartFolderId: String?) {
        val viewModel = osScreenViewModel(key = "search-${openSmartFolderId.orEmpty()}") {
            SearchViewModel(
                searchProvider = searchProvider,
                search = naturalSearch,
                smartFolders = smartFolders.observe(),
                libraryChanges = repository.observeLive().map { Unit },
                onSaveFolder = { name, query -> smartFolders.save(name, query) },
                onRemoveFolder = { id -> smartFolders.delete(id) },
                onDelete = { documentId -> actions.trash(documentId) },
                onOpen = { documentId, pageId, query ->
                    // A PDF document is found by its title row, which is no page: it opens as the library opens it.
                    if (isPdfIndexId(pageId)) {
                        navigator.goTo(DocumentRoute(documentId))
                    } else {
                        navigator.goTo(PageViewerRoute(documentId, pageId, query))
                    }
                },
                // The filter chips: the tags and folders as the library keeps them, and the documents a choice narrows to.
                catalog = combine(tagRepository.observeAll(), folderRepository.observeAll()) { tags, folders ->
                    SearchCatalog(tags, folders)
                },
                documentsIn = { folders, tag -> repository.documentIdsIn(folders, tag) },
                folderAndDescendants = { folder -> folderRepository.folderAndDescendants(folder) },
            )
        }
        // The Home tile state for the folder open on this screen, so its pin chip reads what the Home row reads.
        val tiles by homeTiles.observeTiles().collectAsStateWithLifecycle(initialValue = emptyList())
        val scope = rememberCoroutineScope()
        val pinned = openSmartFolderId != null && tiles.any { it.kind == HomeTileKind.SMART && it.targetId == openSmartFolderId }
        SearchScreen(
            viewModel = viewModel,
            onBack = { navigator.back() },
            onOpenTimeline = { navigator.goTo(TimelineRoute) },
            pageInfo = { pageId ->
                if (isPdfIndexId(pageId)) {
                    // A PDF document's hit is its title row, not a page: its card picture stands for it, with no page number.
                    repository.document(DocumentId(pageId.removePrefix("pdf:")))?.let { PageInfo(thumbPath = it.coverThumbPath, number = null) }
                } else {
                    repository.page(PageId(pageId))?.let {
                        PageInfo(thumbPath = it.thumbPath, number = it.index + 1)
                    }
                }
            },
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
