// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.home.HomeOrder
import app.openscanner.core.data.home.HomeTileRepository
import app.openscanner.core.data.kit.KitRepository
import app.openscanner.core.data.people.PersonRepository
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.domain.search.NaturalSearch
import app.openscanner.core.domain.search.SearchHit
import app.openscanner.core.domain.search.SmartFolder
import app.openscanner.core.domain.search.SmartFolders
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.HomeTile
import app.openscanner.core.model.HomeTileKind
import app.openscanner.core.model.KitId
import app.openscanner.core.model.PersonId
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.osViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn

/**
 * One tile as Home draws it: the pinned row, the name its target has now, and for a smart folder its live count.
 *
 * [count] is null for every kind but a smart folder, and for a smart folder whose query has not been run yet.
 */
data class HomeTileItem(val tile: HomeTile, val title: String, val count: Int? = null)

/** Home's tiles in order, whether the person is arranging them, and which folders are pinned. */
data class HomeTilesUiState(
    val tiles: List<HomeTileItem> = emptyList(),
    val pinnedFolders: Set<String> = emptySet(),
    val arranging: Boolean = false,
)

/** What the person can do with Home's tiles. */
sealed interface HomeTilesAction {
    data class Move(val tile: HomeTile, val delta: Int) : HomeTilesAction

    data class Unpin(val tile: HomeTile) : HomeTilesAction

    /** The Undo of [Unpin] (Milestone R, Y1): the tile goes back where it was. A pin is a shortcut, so it needs no Trash. */
    data class Repin(val tile: HomeTile) : HomeTilesAction

    /** Pins a folder to Home, or takes it off. */
    data class ToggleFolder(val folder: FolderId) : HomeTilesAction

    data object ToggleArranging : HomeTilesAction
}

/**
 * Home's pinned tiles (M2 6.6, FR-UX-013): the shelves, kits, folders, people and smart folders the person chose, in the order they arranged
 * them.
 *
 * A tile whose target has been removed is not drawn, rather than drawn as an empty link. The shelf has no such target and always draws. A
 * smart folder's count is the number of documents its query finds now: it is read again whenever the library changes, so the tile never shows
 * a count the library has already moved past (the same rule the search screen follows).
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class HomeTilesViewModel(
    private val tiles: HomeTileRepository,
    private val folders: FolderRepository,
    private val kits: KitRepository,
    private val people: PersonRepository,
    private val searches: SmartFolders,
    private val naturalSearch: NaturalSearch,
    private val documents: DocumentRepository,
) : ViewModel() {
    private val arranging = MutableStateFlow(false)

    /**
     * Each smart folder's count, read again when the folders change and when the library does. It runs only while the tiles are
     * subscribed, so a library write made while the tiles are off screen costs nothing. A burst of writes (a scan saves a page at a
     * time) is counted once, because the change is debounced, and a newer count cancels the one it overtakes (library-organise #11).
     * The question itself runs on the IO dispatcher inside [NaturalSearch.ask].
     */
    private val counts: StateFlow<Map<String, Int>> = combine(
        searches.observe().distinctUntilChanged(),
        documents.observeLive().map { Unit }.debounce(COUNT_DEBOUNCE_MILLIS),
    ) { list, _ -> list }
        .mapLatest { list -> smartCounts(list) { query -> hitsOf(query) } }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyMap(),
        )

    /** The names of every live target, keyed by what it is, so a tile can show its name and a missing target can be hidden. */
    private val names: Flow<Map<Pair<HomeTileKind, String>, String>> = combine(
        folders.observeAll(),
        kits.observeKits(),
        people.observeAll(),
        searches.observe(),
    ) { folderList, kitList, personList, smartList ->
        buildMap<Pair<HomeTileKind, String>, String> {
            folderList.forEach { put(HomeTileKind.FOLDER to it.id.value, it.name) }
            kitList.forEach { put(HomeTileKind.KIT to it.id.value, it.name) }
            personList.forEach { put(HomeTileKind.PERSON to it.id.value, it.name) }
            smartList.forEach { put(HomeTileKind.SMART to it.id, it.name) }
        }
    }

    val state: StateFlow<HomeTilesUiState> = combine(tiles.observeTiles(), names, arranging, counts) { pins, live, editing, counted ->
        val visible = HomeOrder.visible(pins, live.keys)
        HomeTilesUiState(
            tiles = visible.map { tile ->
                HomeTileItem(
                    tile = tile,
                    title = live[tile.kind to tile.targetId].orEmpty(),
                    count = if (tile.kind == HomeTileKind.SMART) counted[tile.targetId] else null,
                )
            },
            pinnedFolders = pins.filter { it.kind == HomeTileKind.FOLDER }.map { it.targetId }.toSet(),
            arranging = editing,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = HomeTilesUiState(),
    )

    fun onAction(action: HomeTilesAction) {
        viewModelScope.launchSafely("HomeTiles.onAction") {
            // A tile write that fails leaves the tiles as they were on screen; it must not end the app (A9c-X03).
            try {
                applyTileAction(action)
            } catch (cancellation: kotlinx.coroutines.CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Unit
            }
        }
    }

    private suspend fun applyTileAction(action: HomeTilesAction) {
        when (action) {
            is HomeTilesAction.Move -> {
                tiles.move(action.tile.id, action.delta)
            }

            is HomeTilesAction.Unpin -> {
                tiles.unpin(action.tile.kind, action.tile.targetId)
            }

            is HomeTilesAction.Repin -> {
                tiles.pinAt(action.tile.kind, action.tile.targetId, action.tile.position)
            }

            is HomeTilesAction.ToggleFolder -> {
                val pinned = state.value.pinnedFolders.contains(action.folder.value)
                if (pinned) {
                    tiles.unpin(HomeTileKind.FOLDER, action.folder.value)
                } else {
                    tiles.pin(HomeTileKind.FOLDER, action.folder.value)
                }
            }

            HomeTilesAction.ToggleArranging -> {
                arranging.value = !arranging.value
            }
        }
    }

    /** The documents a smart folder's query finds now, capped the way the search screen caps a count. A query that fails counts as none. */
    private suspend fun hitsOf(query: String): Int =
        naturalSearch.ask(query, limit = COUNT_CAP).getOrNull()?.hits?.let(::documentCount) ?: 0

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L

        /** How long the library must stay still before the smart folders are counted again. */
        const val COUNT_DEBOUNCE_MILLIS = 400L

        /** The same cap the search screen counts to, so a tile and the folder it opens agree on a large number. */
        const val COUNT_CAP = 500
    }
}

/**
 * The row of Home's tiles, drawn above the library's grid (FR-UX-013).
 *
 * A tile opens its shelf, kit, folder, person or smart folder in one tap. "Arrange" shows the moves and the removal beside each tile. Inside a
 * folder the row also offers to pin that folder, which is the only place a folder is pinned from.
 */
@Composable
fun HomeTilesRow(
    currentFolder: FolderId?,
    onOpenShelf: () -> Unit,
    onOpenFolder: (FolderId) -> Unit,
    onOpenKit: (KitId) -> Unit,
    onOpenPerson: (PersonId) -> Unit,
    onOpenSmartFolder: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<HomeTilesViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    HomeTilesContent(
        state = state,
        currentFolder = currentFolder,
        onOpenShelf = onOpenShelf,
        onOpenFolder = onOpenFolder,
        onOpenKit = onOpenKit,
        onOpenPerson = onOpenPerson,
        onOpenSmartFolder = onOpenSmartFolder,
        onAction = viewModel::onAction,
        modifier = modifier,
    )
}

/**
 * The tile row given its state as a value, so the screenshot tests draw it without a ViewModel. [onAction] is the ViewModel's
 * `onAction` in the screen and a recorder in a test.
 */
@Composable
internal fun HomeTilesContent(
    state: HomeTilesUiState,
    currentFolder: FolderId?,
    onOpenShelf: () -> Unit,
    onOpenFolder: (FolderId) -> Unit,
    onOpenKit: (KitId) -> Unit,
    onOpenPerson: (PersonId) -> Unit,
    onOpenSmartFolder: (String) -> Unit,
    onAction: (HomeTilesAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shelfTitle = stringResource(R.string.os_feature_library_impl_home_cards)
    val undoHost = LocalUndoHost.current
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    Row(
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        state.tiles.forEach { item ->
            val tile = item.tile
            val label = when {
                tile.kind == HomeTileKind.SHELF -> shelfTitle
                item.count != null -> stringResource(R.string.os_feature_library_impl_home_smart_count, item.title, item.count)
                else -> item.title
            }
            OsChip(
                text = label,
                leading = tileIcon(tile.kind),
                onClick = {
                    when (tile.kind) {
                        HomeTileKind.SHELF -> onOpenShelf()
                        HomeTileKind.FOLDER -> onOpenFolder(FolderId(tile.targetId))
                        HomeTileKind.KIT -> onOpenKit(KitId(tile.targetId))
                        HomeTileKind.PERSON -> onOpenPerson(PersonId(tile.targetId))
                        HomeTileKind.SMART -> onOpenSmartFolder(tile.targetId)
                    }
                },
            )
            if (state.arranging) {
                OsIconButton(
                    icon = OsIcons.NudgeLeft,
                    contentDescription = stringResource(R.string.os_feature_library_impl_home_move_earlier, label),
                    onClick = { onAction(HomeTilesAction.Move(tile, -1)) },
                )
                OsIconButton(
                    icon = OsIcons.NudgeRight,
                    contentDescription = stringResource(R.string.os_feature_library_impl_home_move_later, label),
                    onClick = { onAction(HomeTilesAction.Move(tile, 1)) },
                )
                val removedMessage = stringResource(R.string.os_feature_library_impl_home_removed, label)
                OsIconButton(
                    icon = OsIcons.Remove,
                    contentDescription = stringResource(R.string.os_feature_library_impl_home_unpin, label),
                    onClick = {
                        // Off Home at once, with Undo (Y1); what the tile opened is not touched.
                        onAction(HomeTilesAction.Unpin(tile))
                        undoHost?.showUndo(removedMessage, undoLabel) { onAction(HomeTilesAction.Repin(tile)) }
                    },
                )
            }
            Spacer(Modifier.width(8.dp))
        }
        if (currentFolder != null) {
            val pinned = state.pinnedFolders.contains(currentFolder.value)
            OsChip(
                text = stringResource(
                    if (pinned) R.string.os_feature_library_impl_home_unpin_folder else R.string.os_feature_library_impl_home_pin_folder,
                ),
                selected = pinned,
                leading = OsIcons.Pin,
                onClick = { onAction(HomeTilesAction.ToggleFolder(currentFolder)) },
            )
            Spacer(Modifier.width(8.dp))
        }
        if (state.tiles.isNotEmpty()) {
            OsChip(
                text = stringResource(
                    if (state.arranging) R.string.os_feature_library_impl_home_done else R.string.os_feature_library_impl_home_arrange,
                ),
                selected = state.arranging,
                onClick = { onAction(HomeTilesAction.ToggleArranging) },
            )
        }
    }
}

/**
 * The count each smart folder shows on its tile, keyed by the folder's id. [hitsOf] answers how many documents a query finds now; the
 * ViewModel passes the search, and a test passes a fixed answer.
 */
internal suspend fun smartCounts(folders: List<SmartFolder>, hitsOf: suspend (String) -> Int): Map<String, Int> =
    folders.associate { it.id to hitsOf(it.query) }

/**
 * How many documents the hits are in. A word question has one hit per matching page, and a document with three matching pages is one
 * document in the folder the tile opens, so the tile counts documents and not pages.
 */
internal fun documentCount(hits: List<SearchHit>): Int = hits.mapTo(HashSet()) { it.documentId }.size

private fun tileIcon(kind: HomeTileKind) = when (kind) {
    HomeTileKind.SHELF -> OsIcons.IdCard
    HomeTileKind.KIT -> OsIcons.Pages
    HomeTileKind.FOLDER -> OsIcons.Folder
    HomeTileKind.PERSON -> OsIcons.Page
    HomeTileKind.SMART -> OsIcons.Search
}
