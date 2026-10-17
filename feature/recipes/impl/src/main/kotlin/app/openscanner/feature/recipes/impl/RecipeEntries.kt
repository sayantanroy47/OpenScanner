// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.RecipeEditRoute
import app.openscanner.core.navigation.RecipeRunRoute
import app.openscanner.core.navigation.RecipeRunSetupRoute
import app.openscanner.core.navigation.RecipesRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The recipe destinations (FR-WFL-003, phase 5.5): the list, the editor, the run setup and one run. Only the navigator comes in; each
 * route carries what its screen needs.
 *
 * Choosing a recipe from the list starts a run when documents were chosen to run it on, and opens the editor otherwise. A started run
 * replaces the setup on the stack, so Back from the run returns to the list.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class RecipeEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 218

    override fun EntryProviderScope<NavKey>.install() {
        entry<RecipesRoute> { route ->
            RecipesScreen(
                documentIds = route.documentIds,
                onBack = { navigator.back() },
                onEditRecipe = { recipeId -> navigator.goTo(RecipeEditRoute(recipeId = recipeId)) },
                onRunRecipe = { recipeId ->
                    navigator.goTo(RecipeRunSetupRoute(recipeId = recipeId, documentIds = route.documentIds))
                },
                onOpenRun = { runId -> navigator.goTo(RecipeRunRoute(runId = runId)) },
            )
        }
        entry<RecipeEditRoute> { route ->
            RecipeEditScreen(
                recipeId = route.recipeId,
                onBack = { navigator.back() },
            )
        }
        entry<RecipeRunSetupRoute> { route ->
            RecipeRunSetupScreen(
                recipeId = route.recipeId,
                documentIds = route.documentIds,
                onBack = { navigator.back() },
                onStarted = { runId -> navigator.replaceAll(RecipesRoute(), RecipeRunRoute(runId = runId)) },
            )
        }
        entry<RecipeRunRoute> { route ->
            RecipeRunScreen(
                runId = route.runId,
                onBack = { navigator.back() },
            )
        }
    }
}
