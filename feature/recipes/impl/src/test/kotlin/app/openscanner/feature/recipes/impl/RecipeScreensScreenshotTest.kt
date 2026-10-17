// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import app.openscanner.core.domain.recipe.RecipeItem
import app.openscanner.core.domain.recipe.RecipeItemState
import app.openscanner.core.domain.recipe.RecipeProblem
import app.openscanner.core.domain.recipe.RecipeRunRow
import app.openscanner.core.domain.recipe.RecipeRunView
import app.openscanner.core.domain.recipe.SavedRecipe
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The four recipe screens in the variant matrix (FR-WFL-003, phase 5.5): the list with its recent runs, the list chosen for a run on
 * documents, the editor with a step whose name is missing, the run setup that needs a password, and a run in progress with a failure.
 * Each is drawn from a plain state. Baselines are not recorded in the implementation pass.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecipeScreensScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val recipes = listOf(SavedRecipe("1", "Archive"), SavedRecipe("2", "Titles for the office"))
    private val runs = listOf(RecipeRunRow(id = "r1", recipeName = "Archive", createdAt = 1_700_000_000_000L, finished = true))

    @Test
    fun recipeList() {
        screenshot.setContent {
            RecipesContent(
                state = RecipesUiState(recipes = recipes, runs = runs),
                documentIds = emptyList(),
                onAction = {},
                onBack = {},
                onEditRecipe = {},
                onRunRecipe = {},
                onOpenRun = {},
            )
        }
        screenshot.capture("recipes_list")
    }

    @Test
    fun recipeListChosenForRun() {
        screenshot.setContent {
            RecipesContent(
                state = RecipesUiState(recipes = recipes, runs = emptyList()),
                documentIds = listOf("a", "b", "c"),
                onAction = {},
                onBack = {},
                onEditRecipe = {},
                onRunRecipe = {},
                onOpenRun = {},
            )
        }
        screenshot.capture("recipes_list_for_run")
    }

    @Test
    fun recipeEditorWithProblem() {
        val settings = mapOf(
            "maxDpi" to "150",
            "jpegQuality" to "70",
            "colorMode" to "keep",
            "subsetFonts" to "false",
            "objectStreams" to "false",
            "dropThumbnails" to "false",
        )
        screenshot.setContent {
            RecipeEditContent(
                state = RecipeEditorUiState(
                    isNew = false,
                    loading = false,
                    draft = RecipeDraft(
                        name = "",
                        steps = listOf(
                            DraftStep(key = 1L, type = "compress", values = settings),
                            DraftStep(key = 2L, type = "rename", values = mapOf("template" to "{title}")),
                        ),
                    ),
                    problems = listOf(RecipeProblem.NoName),
                ),
                stepTypes = listOf("compress", "rename", "protect", "page-numbers", "watermark"),
                parametersOf = { type -> testRegistry().executorOrNull(type)?.parameters.orEmpty() },
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("recipe_editor_problem")
    }

    @Test
    fun runSetupNeedingPassword() {
        screenshot.setContent {
            RecipeRunSetupContent(
                state = RecipeRunSetupUiState(
                    loading = false,
                    recipeName = "Lock",
                    stepCount = 2,
                    needsPassword = true,
                    chosen = 3,
                    runnable = 2,
                    skipped = 1,
                    passwordMissing = true,
                ),
                onAction = {},
                onBack = {},
                onStarted = {},
            )
        }
        screenshot.capture("recipe_run_setup_password")
    }

    @Test
    fun runInProgressWithFailure() {
        screenshot.setContent {
            RecipeRunContent(
                state = RecipeRunUiState(
                    loading = false,
                    run = RecipeRunView(
                        id = "r1",
                        recipeName = "Titles",
                        stepCount = 1,
                        finished = false,
                        items = listOf(
                            RecipeItem("d1", "/library/one.pdf", "One", RecipeItemState.DONE, completedSteps = 1),
                            RecipeItem(
                                "d2",
                                "/library/two.pdf",
                                "Two",
                                RecipeItemState.FAILED,
                                completedSteps = 0,
                                failedStep = "compress",
                                reasonKey = "recipe_compress_failed",
                            ),
                            RecipeItem("d3", "/library/three.pdf", "Three", RecipeItemState.RUNNING, completedSteps = 0),
                        ),
                    ),
                ),
                onBack = {},
            )
        }
        screenshot.capture("recipe_run_in_progress")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
