// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.domain.recipe.PdfRecipe
import app.openscanner.core.domain.recipe.RecipeLibrary
import app.openscanner.core.domain.recipe.RecipeRunHost
import app.openscanner.core.domain.recipe.steps.ProtectStepExecutor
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
import kotlinx.coroutines.launch
import java.util.UUID

/** What the run setup shows: the recipe, the documents the batch will take, and the password a protect step needs. */
data class RecipeRunSetupUiState(
    val loading: Boolean = true,
    val missing: Boolean = false,
    val recipeName: String = "",
    val stepCount: Int = 0,
    val needsPassword: Boolean = false,
    val password: String = "",
    val chosen: Int = 0,
    val runnable: Int = 0,
    val skipped: Int = 0,
    val passwordMissing: Boolean = false,
    val noDocuments: Boolean = false,
    val startedRunId: String? = null,
)

/** What the person can do on the run setup. */
sealed interface RecipeRunSetupAction {
    data class SetPassword(val password: String) : RecipeRunSetupAction

    data object Start : RecipeRunSetupAction

    /** The screen has opened the run that was started, so the start is not repeated when the screen comes back. */
    data object StartConsumed : RecipeRunSetupAction
}

/**
 * The start of a batch run (FR-WFL-003, phase 5.5): the recipe and the chosen documents, and the password when a step needs one.
 *
 * A run is recorded before it starts. A run with no password is queued to the background worker and runs unattended. A run with a
 * password runs in the app's own scope, because the password is never stored: the worker could not read it. The password is cleared
 * once the run has started.
 */
@AssistedInject
class RecipeRunSetupViewModel(
    @Assisted private val recipeId: String,
    @Assisted private val documentIds: List<String>,
    private val library: RecipeLibrary,
    private val documents: RecipeDocuments,
    private val host: RecipeRunHost,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(RecipeRunSetupViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): RecipeRunSetupViewModel = create(
            extras.get(RECIPE_ID) ?: error("RecipeRunSetupViewModel needs $RECIPE_ID"),
            extras.get(DOCUMENT_IDS) ?: error("RecipeRunSetupViewModel needs $DOCUMENT_IDS"),
        )

        fun create(@Assisted recipeId: String, @Assisted documentIds: List<String>): RecipeRunSetupViewModel
    }

    companion object {
        val RECIPE_ID: CreationExtras.Key<String> = object : CreationExtras.Key<String> {}
        val DOCUMENT_IDS: CreationExtras.Key<List<String>> = object : CreationExtras.Key<List<String>> {}
    }

    private val _state = MutableStateFlow(RecipeRunSetupUiState(chosen = documentIds.distinct().size))
    val state: StateFlow<RecipeRunSetupUiState> = _state.asStateFlow()

    private var batch: RecipeBatch = RecipeBatch(emptyList(), 0)
    private var loadedRecipe: PdfRecipe? = null

    init {
        viewModelScope.launch {
            val recipe = library.get(recipeId)
            batch = documents.batchOf(documentIds)
            if (recipe == null) {
                _state.update { it.copy(loading = false, missing = true) }
            } else {
                loadedRecipe = recipe
                _state.update {
                    it.copy(
                        loading = false,
                        recipeName = recipe.name,
                        stepCount = recipe.steps.size,
                        needsPassword = recipe.steps.any { step -> step.type == ProtectStepExecutor.TYPE },
                        runnable = batch.documents.size,
                        skipped = batch.skipped,
                    )
                }
            }
        }
    }

    fun onAction(action: RecipeRunSetupAction) {
        when (action) {
            is RecipeRunSetupAction.SetPassword -> _state.update { it.copy(password = action.password, passwordMissing = false) }
            RecipeRunSetupAction.Start -> start()
            RecipeRunSetupAction.StartConsumed -> _state.update { it.copy(startedRunId = null) }
        }
    }

    private fun start() {
        val recipe = loadedRecipe ?: return
        val state = _state.value
        if (batch.documents.isEmpty()) {
            _state.update { it.copy(noDocuments = true) }
            return
        }
        if (state.needsPassword && state.password.isBlank()) {
            _state.update { it.copy(passwordMissing = true) }
            return
        }
        val runId = UUID.randomUUID().toString()
        val password = state.password
        viewModelScope.launch {
            host.create(runId, recipe, batch.documents)
            if (state.needsPassword) host.runWithSecret(runId, password) else host.queue(runId)
            _state.update { it.copy(password = "", noDocuments = false, passwordMissing = false, startedRunId = runId) }
        }
    }
}
