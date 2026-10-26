// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.AutomationLogRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.RecipeRunRoute
import app.openscanner.core.navigation.RecipeRunSetupRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * "Run on…" and one run (Milestone R, R.7; FR-WFL-003). The list and the editor that were here are Automations now (the rules
 * feature answers `RecipesRoute` and `RecipeEditRoute` with them); this keeps the run: its setup and its progress. A started copy run
 * replaces the setup on the stack, so Back from the run returns to Automations; an in-place run opens the log the same way.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class RecipeEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 218

    override fun EntryProviderScope<NavKey>.install() {
        entry<RecipeRunSetupRoute> { route ->
            RecipeRunSetupScreen(
                recipeId = route.recipeId,
                documentIds = route.documentIds,
                onBack = { navigator.back() },
                onStarted = { runId -> navigator.replaceTop(RecipeRunRoute(runId = runId)) },
                onRanInPlace = { navigator.replaceTop(AutomationLogRoute) },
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
