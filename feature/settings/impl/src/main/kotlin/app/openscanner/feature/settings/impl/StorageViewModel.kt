// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.storage.DocumentUsage
import app.openscanner.core.data.storage.StorageRepository
import app.openscanner.core.model.StorageBreakdown
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * What the storage manager shows: what the library takes, and what the last clean-up gave back.
 *
 * [freed] is the bytes the last clean-up removed, for one line under the buttons; null before any clean-up.
 */
data class StorageUiState(
    val loaded: Boolean = false,
    val usage: StorageBreakdown = StorageBreakdown.Empty,
    /** The documents that take the most space, largest first (FR-LIB-013). */
    val largest: List<DocumentUsage> = emptyList(),
    val working: Boolean = false,
    val freed: Long? = null,
    val failed: Boolean = false,
)

/** The clean-ups the storage manager offers. Each one is confirmed on the screen before it reaches here. */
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
 * running guess. Only caches are cleared from here; see [StorageRepository].
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class StorageViewModel(
    private val storage: StorageRepository,
) : ViewModel() {
    private val state = MutableStateFlow(StorageUiState())

    /** The screen's state. */
    val uiState: StateFlow<StorageUiState> = state

    init {
        refresh()
    }

    fun onAction(action: StorageAction) {
        when (action) {
            StorageAction.ClearRenders -> clean { storage.clearRenders() }
            StorageAction.ClearExports -> clean { storage.clearExports() }
            StorageAction.DismissResult -> state.value = state.value.copy(freed = null, failed = false)
        }
    }

    private fun refresh() {
        viewModelScope.launch {
            val usage = storage.usage()
            val largest = storage.largestDocuments()
            state.value = state.value.copy(loaded = true, usage = usage, largest = largest)
        }
    }

    private fun clean(work: suspend () -> app.openscanner.core.common.OsResult<Long>) {
        viewModelScope.launch {
            state.value = state.value.copy(working = true, freed = null, failed = false)
            val result = work()
            state.value = state.value.copy(
                working = false,
                freed = result.getOrNull(),
                failed = !result.isSuccess,
            )
            refresh()
        }
    }
}
