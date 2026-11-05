// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import app.openscanner.core.domain.recipe.RecipeItem
import app.openscanner.core.domain.recipe.RecipeItemState
import app.openscanner.core.domain.recipe.RecipeRunView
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
 * The run screens in the variant matrix (FR-WFL-003, phase 5.5; R.7): "Run on…" needing a password, "Run on…" choosing from the
 * recent documents, and a copy run in progress with a failure. The list and the editor are Automations now (the rules feature's
 * screenshot test). Each is drawn from a plain state. Baselines are not recorded in the implementation pass.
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
                onRanInPlace = {},
            )
        }
        screenshot.capture("recipe_run_setup_password")
    }

    @Test
    fun runSetupChoosingDocuments() {
        screenshot.setContent {
            RecipeRunSetupContent(
                state = RecipeRunSetupUiState(
                    loading = false,
                    recipeName = "Smaller for the office",
                    stepCount = 2,
                    choosing = true,
                    recent = listOf(
                        PickableDocument("d1", "Invoice March", copyable = true),
                        PickableDocument("d2", "Receipt Lidl", copyable = false),
                    ),
                    picked = setOf("d1"),
                    chosen = 1,
                    runnable = 1,
                ),
                onAction = {},
                onBack = {},
                onStarted = {},
                onRanInPlace = {},
            )
        }
        screenshot.capture("recipe_run_setup_choose")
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
