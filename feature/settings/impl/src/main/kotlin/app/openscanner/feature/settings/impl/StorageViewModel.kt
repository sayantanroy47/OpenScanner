// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.storage.DocumentUsage
import app.openscanner.core.data.storage.StorageRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.model.StorageBreakdown
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * What the storage manager shows: what the library takes, what Trash holds, and what the last clean-up gave back.
 *
 * [freed] is the bytes the last clean-up removed, which the screen says once in a snackbar ([freedToken] changes with each
 * clean-up, so two clean-ups of the same size are both said); null before any clean-up.
 */
data class StorageUiState(
    val loaded: Boolean = false,
    val usage: StorageBreakdown = StorageBreakdown.Empty,
    /** The documents that take the most space, largest first (FR-LIB-013). */
    val largest: List<DocumentUsage> = emptyList(),
    val working: Boolean = false,
    val freed: Long? = null,
    val freedToken: Long = 0L,
    val failed: Boolean = false,
    /** What Trash holds on the phone (Milestone R D3): part of the total until the purge or Empty Trash frees it. */
    val trashBytes: Long = 0L,
)

/**
 * The clean-ups the storage manager offers. Each acts at once (Y1): what is cleared is made again on demand, so there is
 * nothing to confirm and nothing to undo.
 */
sealed interface StorageAction {
    /** Deletes the render caches, which are made again on the next view. */
    data object ClearRenders : StorageAction

    /** Empties the export cache, which is made again on the next share or save. */
    data object ClearExports : StorageAction

    data object DismissResult : StorageAction
}

/**
 * The storage manager's state (M2 6.6, FR-LIB-013).
 *
 * The numbers are read from disk when the screen opens and again after each clean-up, so the figures shown are the ones on disk, not a
 * running guess. Only caches are cleared from here; see [StorageRepository]. Trash's figure follows the database, so it moves as soon
 * as something is deleted or put back.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class StorageViewModel(
    private val storage: StorageRepository,
    private val trash: TrashRepository,
) : ViewModel() {
    private val state = MutableStateFlow(StorageUiState())

    /** The screen's state. */
    val uiState: StateFlow<StorageUiState> = state

    init {
        refresh()
        viewModelScope.launchSafely("StorageViewModel.init") {
            trash.observeBytes().collect { bytes -> state.update { it.copy(trashBytes = bytes) } }
        }
    }

    fun onAction(action: StorageAction) {
        when (action) {
            StorageAction.ClearRenders -> clean { storage.clearRenders() }
            StorageAction.ClearExports -> clean { storage.clearExports() }
            StorageAction.DismissResult -> state.update { it.copy(freed = null, failed = false) }
        }
    }

    private fun refresh() {
        viewModelScope.launchSafely("StorageViewModel.refresh") {
            val usage = storage.usage()
            val largest = storage.largestDocuments()
            state.update { it.copy(loaded = true, usage = usage, largest = largest) }
        }
    }

    private fun clean(work: suspend () -> app.openscanner.core.common.OsResult<Long>) {
        // A second tap while a clean-up runs is the same clean-up: two at once would remove the same caches under each other.
        if (state.value.working) return
        viewModelScope.launchSafely("StorageViewModel.clean") {
            state.update { it.copy(working = true, freed = null, failed = false) }
            val result = work()
            state.update {
                it.copy(
                    working = false,
                    freed = result.getOrNull(),
                    freedToken = it.freedToken + 1,
                    failed = !result.isSuccess,
                )
            }
            refresh()
        }
    }
}
