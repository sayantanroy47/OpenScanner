// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.domain.recipe.PdfRecipeCodec
import app.openscanner.core.domain.recipe.RecipeLibrary
import app.openscanner.core.domain.recipe.RecipeParameter
import app.openscanner.core.domain.recipe.RecipeProblem
import app.openscanner.core.domain.recipe.RecipeStepRegistry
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

/** What the recipe editor shows. A new recipe has a blank [isNew] draft; [savedToken] changes each time a save stores the recipe. */
data class RecipeEditorUiState(
    val isNew: Boolean,
    val loading: Boolean = true,
    val missing: Boolean = false,
    val draft: RecipeDraft = RecipeDraft(name = "", steps = emptyList()),
    val problems: List<RecipeProblem> = emptyList(),
    val savedId: String? = null,
    val savedToken: Long? = null,
)

/** What the person can change in the recipe editor. */
sealed interface RecipeEditorAction {
    data class SetName(val name: String) : RecipeEditorAction

    data class AddStep(val type: String) : RecipeEditorAction

    data class RemoveStep(val key: Long) : RecipeEditorAction

    data class MoveStep(val key: Long, val up: Boolean) : RecipeEditorAction

    data class SetValue(val key: Long, val field: String, val value: String) : RecipeEditorAction

    data object Save : RecipeEditorAction
}

/**
 * Edits one saved recipe, or a new one (FR-WFL-003, phase 5.5): its name, and its steps added, removed, reordered and set. The steps and
 * their settings are the executors the registry holds, so a step a feature contributes appears here with no change to this file.
 *
 * Nothing is stored until Save, and Save stores only a recipe the codec accepts; otherwise the problems are listed and the draft stays as
 * it is.
 */
@AssistedInject
class RecipeEditorViewModel(
    @Assisted private val recipeId: String,
    private val library: RecipeLibrary,
    private val registry: RecipeStepRegistry,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(RecipeEditorViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): RecipeEditorViewModel =
            create(extras.get(RECIPE_ID) ?: error("RecipeEditorViewModel needs $RECIPE_ID"))

        fun create(@Assisted recipeId: String): RecipeEditorViewModel
    }

    companion object {
        /** The saved recipe's id; blank for a new recipe. */
        val RECIPE_ID: CreationExtras.Key<String> = object : CreationExtras.Key<String> {}

        /** The most steps a recipe may have: the codec's limit, so the editor never offers a step the codec would refuse. */
        val MAX_STEPS: Int = PdfRecipeCodec.MAX_STEPS
    }

    private val isNew: Boolean = recipeId.isBlank()
    private val _state = MutableStateFlow(RecipeEditorUiState(isNew = isNew, loading = !isNew))
    val state: StateFlow<RecipeEditorUiState> = _state.asStateFlow()

    private var nextKey: Long = 1L
    private var savedCount: Long = 0L

    /** The step types the editor offers, in the order the registry holds them. */
    val stepTypes: List<String> get() = registry.executors.map { it.type }

    /** The settings a step type takes, in the order the editor draws them. Empty for an unknown type. */
    fun parametersOf(type: String): List<RecipeParameter> = registry.executorOrNull(type)?.parameters.orEmpty()

    init {
        if (!isNew) {
            viewModelScope.launch {
                val recipe = library.get(recipeId)
                if (recipe == null) {
                    _state.update { it.copy(loading = false, missing = true) }
                } else {
                    val draft = RecipeDrafts.fromRecipe(recipe, registry) { nextKey++ }
                    _state.update { it.copy(loading = false, draft = draft) }
                }
            }
        }
    }

    fun onAction(action: RecipeEditorAction) {
        when (action) {
            is RecipeEditorAction.SetName -> edit { it.copy(name = action.name) }
            is RecipeEditorAction.AddStep -> addStep(action.type)
            is RecipeEditorAction.RemoveStep -> edit { it.copy(steps = it.steps.filterNot { step -> step.key == action.key }) }
            is RecipeEditorAction.MoveStep -> edit { it.copy(steps = RecipeDrafts.moved(it.steps, action.key, action.up)) }
            is RecipeEditorAction.SetValue -> edit { draft ->
                draft.copy(
                    steps = draft.steps.map { step ->
                        if (step.key == action.key) step.copy(values = step.values + (action.field to action.value)) else step
                    },
                )
            }
            RecipeEditorAction.Save -> save()
        }
    }

    /** Applies one change to the draft and clears the problems the last save listed, since they may no longer hold. */
    private fun edit(change: (RecipeDraft) -> RecipeDraft) {
        _state.update { it.copy(draft = change(it.draft), problems = emptyList()) }
    }

    private fun addStep(type: String) {
        if (type !in stepTypes) return
        val parameters = parametersOf(type)
        edit { draft ->
            if (draft.steps.size >= MAX_STEPS) draft else draft.copy(steps = draft.steps + RecipeDrafts.newStep(nextKey++, type, parameters))
        }
    }

    private fun save() {
        viewModelScope.launch {
            val draft = _state.value.draft
            val recipe = RecipeDrafts.toRecipe(draft, registry)
            val id = library.save(if (isNew) null else recipeId, recipe)
            if (id == null) {
                _state.update { it.copy(problems = RecipeDrafts.problemsOf(recipe, registry)) }
            } else {
                savedCount++
                _state.update { it.copy(problems = emptyList(), savedId = id, savedToken = savedCount) }
            }
        }
    }
}
