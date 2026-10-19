// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.domain.recipe.RecipeImport
import app.openscanner.core.domain.recipe.RecipeLibrary
import app.openscanner.core.domain.recipe.RecipeProblem
import app.openscanner.core.domain.recipe.RecipeRunHistory
import app.openscanner.core.domain.recipe.RecipeRunRow
import app.openscanner.core.domain.recipe.SavedRecipe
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

/** A short result the recipe list words. */
enum class RecipesMessage {
    IMPORTED,
    IMPORT_REJECTED,
    IMPORT_UNREADABLE,
    RESTORED,
    DELETED,
    EXPORTED,
    EXPORT_FAILED,
}

/** A recipe's JSON, held until the screen has written it to the file the person picked. [token] changes on every export. */
data class PendingExport(
    val token: Long,
    val fileName: String,
    val text: String,
)

/** What the recipe list shows. [undoToken] changes on every delete, so the screen offers Undo once per delete. */
data class RecipesUiState(
    val recipes: List<SavedRecipe> = emptyList(),
    val runs: List<RecipeRunRow> = emptyList(),
    val message: RecipesMessage? = null,
    val importProblems: List<RecipeProblem> = emptyList(),
    val undoToken: Long? = null,
    val pendingExport: PendingExport? = null,
)

/** What the person can ask the recipe list to do. */
sealed interface RecipesAction {
    /** The text of a file the person picked, or null when it could not be read or is too large. */
    data class Import(val text: String?) : RecipesAction

    data object DismissProblems : RecipesAction

    data class Export(val recipeId: String) : RecipesAction

    /** The screen has written, or failed to write, the pending export. */
    data class ExportFinished(val written: Boolean) : RecipesAction

    data class Delete(val recipeId: String) : RecipesAction

    data object UndoDelete : RecipesAction
}

/**
 * The saved recipes and the recent runs (FR-WFL-003, phase 5.5). Recipes can be imported and exported as JSON, and a deleted recipe comes
 * back through Undo: the list keeps the recipe's JSON for that, the same file an export writes.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class RecipesViewModel(
    private val library: RecipeLibrary,
    private val history: RecipeRunHistory,
) : ViewModel() {
    private val _state = MutableStateFlow(RecipesUiState())
    val state: StateFlow<RecipesUiState> = _state.asStateFlow()

    /** The JSON of the last deleted recipe, kept so Undo can store it again. */
    private var deletedJson: String? = null
    private var token: Long = 0L

    init {
        viewModelScope.launch { library.observe().collect { recipes -> _state.update { it.copy(recipes = recipes) } } }
        viewModelScope.launch { history.observeRuns().collect { runs -> _state.update { it.copy(runs = runs) } } }
    }

    fun onAction(action: RecipesAction) {
        when (action) {
            is RecipesAction.Import -> import(action.text)
            RecipesAction.DismissProblems -> _state.update { it.copy(importProblems = emptyList()) }
            is RecipesAction.Export -> export(action.recipeId)
            is RecipesAction.ExportFinished -> _state.update {
                it.copy(
                    pendingExport = null,
                    message = if (action.written) RecipesMessage.EXPORTED else null,
                )
            }
            is RecipesAction.Delete -> delete(action.recipeId)
            RecipesAction.UndoDelete -> undoDelete()
        }
    }

    private fun import(text: String?) {
        viewModelScope.launch {
            if (text == null) {
                _state.update { it.copy(message = RecipesMessage.IMPORT_UNREADABLE, importProblems = emptyList()) }
                return@launch
            }
            when (val checked = library.check(text)) {
                is RecipeImport.Imported -> {
                    val saved = library.save(null, checked.recipe)
                    _state.update {
                        it.copy(
                            message = if (saved != null) RecipesMessage.IMPORTED else RecipesMessage.IMPORT_REJECTED,
                            importProblems = emptyList(),
                        )
                    }
                }
                is RecipeImport.Rejected -> _state.update {
                    it.copy(message = RecipesMessage.IMPORT_REJECTED, importProblems = checked.problems)
                }
            }
        }
    }

    private fun export(recipeId: String) {
        viewModelScope.launch {
            val json = library.export(recipeId)
            val name = _state.value.recipes.firstOrNull { it.id == recipeId }?.name
            if (json == null || name == null) {
                _state.update { it.copy(message = RecipesMessage.EXPORT_FAILED) }
            } else {
                token++
                _state.update { it.copy(pendingExport = PendingExport(token, exportFileName(name), json)) }
            }
        }
    }

    private fun delete(recipeId: String) {
        viewModelScope.launch {
            val json = library.export(recipeId) ?: return@launch
            library.delete(recipeId)
            deletedJson = json
            token++
            _state.update { it.copy(message = RecipesMessage.DELETED, undoToken = token) }
        }
    }

    private fun undoDelete() {
        val json = deletedJson ?: return
        deletedJson = null
        viewModelScope.launch {
            val checked = library.check(json) as? RecipeImport.Imported ?: return@launch
            library.save(null, checked.recipe)
            _state.update { it.copy(message = RecipesMessage.RESTORED, undoToken = null) }
        }
    }

    companion object {
        /** The file name an export suggests: the recipe's name, with the characters a file name cannot hold replaced. */
        fun exportFileName(name: String): String {
            val safe = name.trim().map { if (it.isLetterOrDigit() || it == '-' || it == '_' || it == ' ') it else '-' }
                .joinToString("")
                .trim()
                .ifEmpty { "recipe" }
            return "$safe.json"
        }
    }
}
