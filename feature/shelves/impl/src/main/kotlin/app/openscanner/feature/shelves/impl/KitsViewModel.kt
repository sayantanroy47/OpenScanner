// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.kit.KitRepository
import app.openscanner.core.model.Kit
import app.openscanner.core.model.KitTemplate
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

/** The application kits, and whether the last change failed. */
data class KitsUiState(
    val kits: List<Kit> = emptyList(),
    val loaded: Boolean = false,
    val failed: Boolean = false,
)

/** What the person can do on the kits screen. */
sealed interface KitsAction {
    /**
     * Makes a kit. A [template] starts it with that template's checklist; [capBytes] is the size each document is fitted under at export,
     * or null for no cap.
     */
    data class Create(val name: String, val template: KitTemplate?, val capBytes: Long?) : KitsAction

    data object DismissError : KitsAction
}

/**
 * The application kits (M2 6.6, FR-LIB-017): the list, and the making of one.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class KitsViewModel(
    private val kits: KitRepository,
) : ViewModel() {
    private val failed = MutableStateFlow(false)

    val state: StateFlow<KitsUiState> = combine(kits.observeKits(), failed) { list, broken ->
        KitsUiState(kits = list, loaded = true, failed = broken)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = KitsUiState(),
    )

    fun onAction(action: KitsAction) {
        when (action) {
            is KitsAction.Create -> viewModelScope.launch {
                failed.value = !kits.create(action.name, action.template, action.capBytes).isSuccess
            }

            KitsAction.DismissError -> failed.value = false
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
