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
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.home.HomeOrder
import app.openscanner.core.data.home.HomeTileRepository
import app.openscanner.core.data.kit.KitRepository
import app.openscanner.core.data.people.PersonRepository
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.HomeTile
import app.openscanner.core.model.HomeTileKind
import app.openscanner.core.model.KitId
import app.openscanner.core.model.PersonId
import app.openscanner.core.ui.osViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One tile as Home draws it: the pinned row, and the name its target has now. */
data class HomeTileItem(val tile: HomeTile, val title: String)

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

    /** Pins a folder to Home, or takes it off. */
    data class ToggleFolder(val folder: FolderId) : HomeTilesAction

    data object ToggleArranging : HomeTilesAction
}

/**
 * Home's pinned tiles (M2 6.6, FR-UX-013): the shelves, kits, folders and people the person chose, in the order they arranged them.
 *
 * A tile whose folder, kit or person has been removed is not drawn, rather than drawn as an empty link. The shelf has no such
 * target and always draws. Smart views join this list when the smart-folder phase lands.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class HomeTilesViewModel(
    private val tiles: HomeTileRepository,
    private val folders: FolderRepository,
    private val kits: KitRepository,
    private val people: PersonRepository,
) : ViewModel() {
    private val arranging = MutableStateFlow(false)

    /** The names of every live target, keyed by what it is, so a tile can show its name and a missing target can be hidden. */
    private val names = combine(folders.observeAll(), kits.observeKits(), people.observeAll()) { folderList, kitList, personList ->
        buildMap<Pair<HomeTileKind, String>, String> {
            folderList.forEach { put(HomeTileKind.FOLDER to it.id.value, it.name) }
            kitList.forEach { put(HomeTileKind.KIT to it.id.value, it.name) }
            personList.forEach { put(HomeTileKind.PERSON to it.id.value, it.name) }
        }
    }

    val state: StateFlow<HomeTilesUiState> = combine(tiles.observeTiles(), names, arranging) { pins, live, editing ->
        val visible = HomeOrder.visible(pins, live.keys)
        HomeTilesUiState(
            tiles = visible.map { HomeTileItem(tile = it, title = live[it.kind to it.targetId].orEmpty()) },
            pinnedFolders = pins.filter { it.kind == HomeTileKind.FOLDER }.map { it.targetId }.toSet(),
            arranging = editing,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = HomeTilesUiState(),
    )

    fun onAction(action: HomeTilesAction) {
        viewModelScope.launch {
            when (action) {
                is HomeTilesAction.Move -> tiles.move(action.tile.id, action.delta)
                is HomeTilesAction.Unpin -> tiles.unpin(action.tile.kind, action.tile.targetId)
                is HomeTilesAction.ToggleFolder -> {
                    val pinned = state.value.pinnedFolders.contains(action.folder.value)
                    if (pinned) {
                        tiles.unpin(HomeTileKind.FOLDER, action.folder.value)
                    } else {
                        tiles.pin(HomeTileKind.FOLDER, action.folder.value)
                    }
                }

                HomeTilesAction.ToggleArranging -> arranging.value = !arranging.value
            }
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

/**
 * The row of Home's tiles, drawn above the library's grid (FR-UX-013).
 *
 * A tile opens its shelf, kit, folder or person in one tap. "Arrange" shows the moves and the removal beside each tile. Inside a folder the
 * row also offers to pin that folder, which is the only place a folder is pinned from.
 */
@Composable
fun HomeTilesRow(
    currentFolder: FolderId?,
    onOpenShelf: () -> Unit,
    onOpenFolder: (FolderId) -> Unit,
    onOpenKit: (KitId) -> Unit,
    onOpenPerson: (PersonId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<HomeTilesViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val shelfTitle = stringResource(R.string.os_feature_library_impl_home_cards)
    Row(
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        state.tiles.forEach { item ->
            val tile = item.tile
            val label = if (tile.kind == HomeTileKind.SHELF) shelfTitle else item.title
            OsChip(
                text = label,
                leading = tileIcon(tile.kind),
                onClick = {
                    when (tile.kind) {
                        HomeTileKind.SHELF -> onOpenShelf()
                        HomeTileKind.FOLDER -> onOpenFolder(FolderId(tile.targetId))
                        HomeTileKind.KIT -> onOpenKit(KitId(tile.targetId))
                        HomeTileKind.PERSON -> onOpenPerson(PersonId(tile.targetId))
                    }
                },
            )
            if (state.arranging) {
                OsIconButton(
                    icon = OsIcons.NudgeLeft,
                    contentDescription = stringResource(R.string.os_feature_library_impl_home_move_earlier, label),
                    onClick = { viewModel.onAction(HomeTilesAction.Move(tile, -1)) },
                )
                OsIconButton(
                    icon = OsIcons.NudgeRight,
                    contentDescription = stringResource(R.string.os_feature_library_impl_home_move_later, label),
                    onClick = { viewModel.onAction(HomeTilesAction.Move(tile, 1)) },
                )
                OsIconButton(
                    icon = OsIcons.Remove,
                    contentDescription = stringResource(R.string.os_feature_library_impl_home_unpin, label),
                    onClick = { viewModel.onAction(HomeTilesAction.Unpin(tile)) },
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
                onClick = { viewModel.onAction(HomeTilesAction.ToggleFolder(currentFolder)) },
            )
            Spacer(Modifier.width(8.dp))
        }
        if (state.tiles.isNotEmpty()) {
            OsChip(
                text = stringResource(
                    if (state.arranging) R.string.os_feature_library_impl_home_done else R.string.os_feature_library_impl_home_arrange,
                ),
                selected = state.arranging,
                onClick = { viewModel.onAction(HomeTilesAction.ToggleArranging) },
            )
        }
    }
}

private fun tileIcon(kind: HomeTileKind) = when (kind) {
    HomeTileKind.SHELF -> OsIcons.IdCard
    HomeTileKind.KIT -> OsIcons.Pages
    HomeTileKind.FOLDER -> OsIcons.Folder
    HomeTileKind.PERSON -> OsIcons.Page
}
