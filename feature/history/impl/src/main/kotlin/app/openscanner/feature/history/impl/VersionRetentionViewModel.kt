// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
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

/**
 * What the "Keep versions" row shows: the choice the person has stored, and whether the last change could not be saved (the disk
 * refused it, so the row still shows the previous choice and says so).
 */
data class VersionRetentionUiState(
    val settings: VersionSettings = VersionSettings.Default,
    val saveFailed: Boolean = false,
)

/** What the person can change in the row. */
sealed interface VersionRetentionAction {
    /** The number of newest versions to keep. A count the row does not offer is ignored. */
    data class SetKeep(val keep: Int) : VersionRetentionAction

    /** Turns the "older than 30 days are removed" toggle on or off. */
    data class SetRemoveOlder(val enabled: Boolean) : VersionRetentionAction

    /** The person has read the note that a change could not be saved. */
    data object DismissSaveFailure : VersionRetentionAction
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
        viewModelScope.launchSafely("history.retentionLoad") {
            store.flow.collect { stored -> _state.update { it.copy(settings = stored) } }
        }
    }

    fun onAction(action: VersionRetentionAction) {
        when (action) {
            is VersionRetentionAction.SetKeep -> {
                if (VersionSettings.isOffered(action.keep)) {
                    save { it.copy(keep = action.keep) }
                }
            }

            is VersionRetentionAction.SetRemoveOlder -> {
                save { it.copy(removeOlderThanAgeLimit = action.enabled) }
            }

            VersionRetentionAction.DismissSaveFailure -> {
                _state.update { it.copy(saveFailed = false) }
            }
        }
    }

    /**
     * Writes one change and says so when the disk refused it (A9c-X01): the store reports the refusal rather than throwing, so the
     * row keeps the previous choice on screen and shows the note, instead of the person thinking the new one stuck.
     */
    private fun save(change: (VersionSettings) -> VersionSettings) {
        viewModelScope.launchSafely("history.retention") {
            val saved = store.tryUpdate(change)
            _state.update { it.copy(saveFailed = !saved) }
        }
    }
}
