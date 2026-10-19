// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.card.CardRepository
import app.openscanner.core.data.home.HomeTileRepository
import app.openscanner.core.model.Document
import app.openscanner.core.model.HomeTile
import app.openscanner.core.model.HomeTileKind
import app.openscanner.core.model.HomeTileKind.SHELF
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the IDs & Cards shelf shows. [pinned] is whether the shelf has a tile on Home. */
data class ShelfUiState(
    val cards: List<Document> = emptyList(),
    val pinned: Boolean = false,
    val loaded: Boolean = false,
    val failed: Boolean = false,
)

/** What the person can do on the shelf. */
sealed interface ShelfAction {
    /** Puts the shelf on Home, or takes it off. */
    data object TogglePinned : ShelfAction

    data object DismissError : ShelfAction
}

/**
 * The IDs & Cards shelf's state (M2 6.6, FR-LIB-016, FR-UX-013).
 *
 * The shelf lists cards, not documents: a sensitive card is listed too, but its contents wait for the lock on the card's own screen,
 * so the shelf itself never shows what the lock is protecting. Whether the shelf is on Home is read from the Home tiles, so the two
 * screens cannot disagree.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class ShelfViewModel(
    private val cards: CardRepository,
    private val tiles: HomeTileRepository,
) : ViewModel() {
    private val failed = kotlinx.coroutines.flow.MutableStateFlow(false)

    val state: StateFlow<ShelfUiState> = combine(cards.observeShelf(), tiles.observeTiles(), failed) { list, pins, broken ->
        ShelfUiState(
            cards = list,
            pinned = pins.any { it.kind == SHELF && it.targetId == HomeTile.SHELF_TARGET },
            loaded = true,
            failed = broken,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = ShelfUiState(),
    )

    fun onAction(action: ShelfAction) {
        when (action) {
            ShelfAction.TogglePinned -> viewModelScope.launch {
                val pinned = state.value.pinned
                val result = if (pinned) {
                    tiles.unpin(HomeTileKind.SHELF, HomeTile.SHELF_TARGET)
                } else {
                    tiles.pin(HomeTileKind.SHELF, HomeTile.SHELF_TARGET)
                }
                failed.value = !result.isSuccess
            }

            ShelfAction.DismissError -> failed.value = false
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
