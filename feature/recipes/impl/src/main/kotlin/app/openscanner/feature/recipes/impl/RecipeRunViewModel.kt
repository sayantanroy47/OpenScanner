// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.launchSafely
import app.openscanner.core.domain.recipe.RecipeRunHistory
import app.openscanner.core.domain.recipe.RecipeRunView
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * What the run screen shows. [run] is the run as it is now and follows the run while it works; it is null, once [loading] is false, when
 * there is no such run.
 */
data class RecipeRunUiState(
    val loading: Boolean = true,
    val run: RecipeRunView? = null,
)

/**
 * One batch run, read live from the run tables (FR-WFL-003, phase 5.5): how many documents are handled, which ones failed and why, and the
 * result summary once the run has finished. The engine writes the progress; this only reads it.
 */
@AssistedInject
class RecipeRunViewModel(
    @Assisted private val runId: String,
    private val history: RecipeRunHistory,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(RecipeRunViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): RecipeRunViewModel =
            create(extras.get(RUN_ID) ?: error("RecipeRunViewModel needs $RUN_ID"))

        fun create(@Assisted runId: String): RecipeRunViewModel
    }

    companion object {
        val RUN_ID: CreationExtras.Key<String> = object : CreationExtras.Key<String> {}
    }

    private val _state = MutableStateFlow(RecipeRunUiState())
    val state: StateFlow<RecipeRunUiState> = _state.asStateFlow()

    init {
        viewModelScope.launchSafely("RecipeRunViewModel.init") {
            history.observeRun(runId).collect { view -> _state.update { RecipeRunUiState(loading = false, run = view) } }
        }
    }
}
