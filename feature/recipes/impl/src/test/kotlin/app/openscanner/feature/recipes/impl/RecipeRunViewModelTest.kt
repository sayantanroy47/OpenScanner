// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import app.openscanner.core.domain.recipe.PdfRecipeCodec
import app.openscanner.core.domain.recipe.RecipeEngine
import app.openscanner.core.domain.recipe.RecipeItem
import app.openscanner.core.domain.recipe.RecipeItemState
import app.openscanner.core.domain.recipe.RecipeRunHistory
import app.openscanner.core.domain.recipe.RoomRecipeRunStore
import app.openscanner.core.domain.recipe.RecipeStep
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test

/** One run as its screen reads it: the progress and the result follow the run tables, and a run that does not exist is reported as missing. */
@OptIn(ExperimentalCoroutinesApi::class)
class RecipeRunViewModelTest {
    private lateinit var dao: FakeRecipeDao
    private lateinit var store: RoomRecipeRunStore
    private lateinit var history: RecipeRunHistory
    private val registry = testRegistry()
    private val recipe = recipeNamed("Titles", RecipeStep("rename", JsonObject(mapOf("template" to JsonPrimitive("{title}")))))
    private val json = PdfRecipeCodec.encode(recipe)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        dao = FakeRecipeDao()
        store = RoomRecipeRunStore(dao, TestDispatchers(eager = true))
        history = RecipeRunHistory(dao, registry)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun items() = listOf(
        RecipeItem("d1", "/library/d1.pdf", "One", RecipeItemState.QUEUED, completedSteps = 0),
        RecipeItem("d2", "/library/d2.pdf", "Two", RecipeItemState.QUEUED, completedSteps = 0),
        RecipeItem("d3", "/library/d3.pdf", "Three", RecipeItemState.QUEUED, completedSteps = 0),
    )

    @Test
    fun `a finished run reports how many documents succeeded and which one failed, and why`() = runTest {
        store.create("run", json, items())
        store.markDone("run", "d1")
        store.markFailed("run", "d2", failedStep = "rename", reasonKey = RecipeEngine.REASON_STEP_FAILED)
        store.markDone("run", "d3")
        store.finish("run")

        val state = RecipeRunViewModel(runId = "run", history = history).state.value

        assertThat(state.loading).isFalse()
        val run = state.run!!
        assertThat(run.finished).isTrue()
        assertThat(run.recipeName).isEqualTo("Titles")
        assertThat(run.stepCount).isEqualTo(1)
        assertThat(run.handled).isEqualTo(3)
        assertThat(run.failed).isEqualTo(1)
        assertThat(run.items.map { it.state })
            .containsExactly(RecipeItemState.DONE, RecipeItemState.FAILED, RecipeItemState.DONE).inOrder()
        assertThat(run.items[1].reasonKey).isEqualTo(RecipeEngine.REASON_STEP_FAILED)
    }

    @Test
    fun `a run in progress follows its documents as the engine records them`() = runTest {
        store.create("live", json, items())
        val viewModel = RecipeRunViewModel(runId = "live", history = history)
        assertThat(viewModel.state.value.run!!.handled).isEqualTo(0)

        store.markDone("live", "d1")
        store.markDone("live", "d2")

        val run = viewModel.state.value.run!!
        assertThat(run.handled).isEqualTo(2)
        assertThat(run.finished).isFalse()
        assertThat(run.items.count { it.state == RecipeItemState.DONE }).isEqualTo(2)
    }

    @Test
    fun `a run that is not recorded opens as missing`() = runTest {
        val state = RecipeRunViewModel(runId = "no-such-run", history = history).state.value

        assertThat(state.loading).isFalse()
        assertThat(state.run).isNull()
    }

    @Test
    fun `a run whose recipe can no longer be read is shown with an empty name`() = runTest {
        store.create("odd", "{\"schema\": \"gone\"}", items())

        val run = RecipeRunViewModel(runId = "odd", history = history).state.value.run!!

        assertThat(run.recipeName).isEmpty()
        assertThat(run.stepCount).isEqualTo(0)
    }
}
