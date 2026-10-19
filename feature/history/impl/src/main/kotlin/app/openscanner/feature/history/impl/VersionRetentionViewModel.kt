// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.versions.VersionSettings
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the "Keep versions" row shows: the choice the person has stored. */
data class VersionRetentionUiState(val settings: VersionSettings = VersionSettings.Default)

/** What the person can change in the row. */
sealed interface VersionRetentionAction {
    /** The number of newest versions to keep. A count the row does not offer is ignored. */
    data class SetKeep(val keep: Int) : VersionRetentionAction

    /** Turns the "older than 30 days are removed" toggle on or off. */
    data class SetRemoveOlder(val enabled: Boolean) : VersionRetentionAction
}

/**
 * The "Keep versions" choice (FR-LIB-012, phase 5.5), as the Settings section edits it.
 *
 * The ViewModel holds no choice of its own: it reads the stored setting and writes through the same typed store that the snapshots and
 * the daily sweep read, so a change applies to the next snapshot and the next sweep without anything else being told.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class VersionRetentionViewModel(
    private val store: TypedSettingsStore<VersionSettings>,
) : ViewModel() {
    private val _state = MutableStateFlow(VersionRetentionUiState())
    val state: StateFlow<VersionRetentionUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            store.flow.collect { stored -> _state.update { it.copy(settings = stored) } }
        }
    }

    fun onAction(action: VersionRetentionAction) {
        when (action) {
            is VersionRetentionAction.SetKeep -> {
                if (VersionSettings.isOffered(action.keep)) {
                    viewModelScope.launch { store.update { it.copy(keep = action.keep) } }
                }
            }
            is VersionRetentionAction.SetRemoveOlder -> {
                viewModelScope.launch { store.update { it.copy(removeOlderThanAgeLimit = action.enabled) } }
            }
        }
    }
}
