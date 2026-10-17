// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import app.openscanner.core.domain.recipe.PdfRecipe
import app.openscanner.core.domain.recipe.RecipeLibrary
import app.openscanner.core.domain.recipe.RecipeProblem
import app.openscanner.core.domain.recipe.RecipeStep
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test

/** The recipe editor: adding, removing, moving and setting steps, the limits, saving, and editing a saved recipe. */
@OptIn(ExperimentalCoroutinesApi::class)
class RecipeEditorViewModelTest {
    private lateinit var dao: FakeRecipeDao
    private lateinit var registry: app.openscanner.core.domain.recipe.RecipeStepRegistry
    private lateinit var library: RecipeLibrary

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        dao = FakeRecipeDao()
        registry = testRegistry()
        library = RecipeLibrary(dao, registry, TestDispatchers(eager = true))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newEditor() = RecipeEditorViewModel(recipeId = "", library = library, registry = registry)

    @Test
    fun `a new recipe starts empty and is not loading`() {
        val state = newEditor().state.value

        assertThat(state.isNew).isTrue()
        assertThat(state.loading).isFalse()
        assertThat(state.draft.steps).isEmpty()
        assertThat(state.draft.name).isEmpty()
    }

    @Test
    fun `the editor offers every step the registry holds, and a step's settings come from its executor`() {
        val editor = newEditor()

        assertThat(editor.stepTypes).containsAtLeast("compress", "rename", "protect", "page-numbers", "watermark").inOrder()
        assertThat(editor.parametersOf("rename").map { it.key }).containsExactly("template")
        assertThat(editor.parametersOf("no-such-step")).isEmpty()
    }

    @Test
    fun `a name, a step and its template save as a recipe that the library stores`() = runTest {
        val editor = newEditor()

        editor.onAction(RecipeEditorAction.SetName("Titles"))
        editor.onAction(RecipeEditorAction.AddStep("rename"))
        val key = editor.state.value.draft.steps.single().key
        editor.onAction(RecipeEditorAction.SetValue(key, "template", "{title}"))
        editor.onAction(RecipeEditorAction.Save)

        val state = editor.state.value
        assertThat(state.savedToken).isNotNull()
        assertThat(state.problems).isEmpty()
        val saved = library.get(state.savedId!!)
        assertThat(saved?.name).isEqualTo("Titles")
        assertThat(saved?.steps?.single()?.params?.get("template")).isEqualTo(JsonPrimitive("{title}"))
    }

    @Test
    fun `saving with no name lists the problem and stores nothing`() = runTest {
        val editor = newEditor()
        editor.onAction(RecipeEditorAction.AddStep("rename"))
        editor.onAction(RecipeEditorAction.SetValue(editor.state.value.draft.steps.single().key, "template", "{title}"))

        editor.onAction(RecipeEditorAction.Save)

        assertThat(editor.state.value.problems).containsExactly(RecipeProblem.NoName)
        assertThat(editor.state.value.savedToken).isNull()
        assertThat(library.observe().first()).isEmpty()
    }

    @Test
    fun `saving with no steps lists that problem`() = runTest {
        val editor = newEditor()
        editor.onAction(RecipeEditorAction.SetName("Empty"))

        editor.onAction(RecipeEditorAction.Save)

        assertThat(editor.state.value.problems).containsExactly(RecipeProblem.NoSteps)
    }

    @Test
    fun `a step with a required setting left blank is named by its step and reason when saved`() = runTest {
        val editor = newEditor()
        editor.onAction(RecipeEditorAction.SetName("Shrink"))
        editor.onAction(RecipeEditorAction.AddStep("compress"))

        editor.onAction(RecipeEditorAction.Save)

        assertThat(editor.state.value.problems)
            .containsExactly(RecipeProblem.BadStepParams(0, "compress", "maxDpi is required"))
    }

    @Test
    fun `a step type the registry does not hold is not added`() {
        val editor = newEditor()

        editor.onAction(RecipeEditorAction.AddStep("ocr-everything"))

        assertThat(editor.state.value.draft.steps).isEmpty()
    }

    @Test
    fun `a step can be removed and the others keep their order`() {
        val editor = newEditor()
        editor.onAction(RecipeEditorAction.AddStep("rename"))
        editor.onAction(RecipeEditorAction.AddStep("watermark"))
        editor.onAction(RecipeEditorAction.AddStep("page-numbers"))
        val middle = editor.state.value.draft.steps[1].key

        editor.onAction(RecipeEditorAction.RemoveStep(middle))

        assertThat(editor.state.value.draft.steps.map { it.type }).containsExactly("rename", "page-numbers").inOrder()
    }

    @Test
    fun `a step moves up and down, and the first cannot move further up`() {
        val editor = newEditor()
        editor.onAction(RecipeEditorAction.AddStep("rename"))
        editor.onAction(RecipeEditorAction.AddStep("watermark"))
        val first = editor.state.value.draft.steps[0].key
        val second = editor.state.value.draft.steps[1].key

        editor.onAction(RecipeEditorAction.MoveStep(second, up = true))
        assertThat(editor.state.value.draft.steps.map { it.key }).containsExactly(second, first).inOrder()

        editor.onAction(RecipeEditorAction.MoveStep(second, up = true))
        assertThat(editor.state.value.draft.steps.map { it.key }).containsExactly(second, first).inOrder()
    }

    @Test
    fun `a recipe holds no more steps than the codec allows`() {
        val editor = newEditor()
        repeat(RecipeEditorViewModel.MAX_STEPS + 3) { editor.onAction(RecipeEditorAction.AddStep("rename")) }

        assertThat(editor.state.value.draft.steps).hasSize(RecipeEditorViewModel.MAX_STEPS)
    }

    @Test
    fun `an edit clears the problems the last save listed`() = runTest {
        val editor = newEditor()
        editor.onAction(RecipeEditorAction.Save)
        assertThat(editor.state.value.problems).isNotEmpty()

        editor.onAction(RecipeEditorAction.SetName("Now named"))

        assertThat(editor.state.value.problems).isEmpty()
    }

    @Test
    fun `a saved recipe opens for editing with its steps and their settings`() = runTest {
        val id = library.save(
            null,
            PdfRecipe(
                name = "Shrink",
                steps = listOf(RecipeStep("compress", JsonObject(mapOf("maxDpi" to JsonPrimitive(150), "jpegQuality" to JsonPrimitive(70))))),
            ),
        )!!

        val editor = RecipeEditorViewModel(recipeId = id, library = library, registry = registry)

        val draft = editor.state.value.draft
        assertThat(editor.state.value.isNew).isFalse()
        assertThat(draft.name).isEqualTo("Shrink")
        assertThat(draft.steps.single().values["maxDpi"]).isEqualTo("150")
        assertThat(draft.steps.single().values["jpegQuality"]).isEqualTo("70")
    }

    @Test
    fun `saving an edited recipe replaces it under the same id`() = runTest {
        val id = library.save(null, PdfRecipe("Old", listOf(RecipeStep("rename", JsonObject(mapOf("template" to JsonPrimitive("{title}")))))))!!
        val editor = RecipeEditorViewModel(recipeId = id, library = library, registry = registry)

        editor.onAction(RecipeEditorAction.SetName("New"))
        editor.onAction(RecipeEditorAction.Save)

        assertThat(editor.state.value.savedId).isEqualTo(id)
        assertThat(library.get(id)?.name).isEqualTo("New")
    }

    @Test
    fun `a recipe that is no longer saved opens as missing`() = runTest {
        val editor = RecipeEditorViewModel(recipeId = "gone", library = library, registry = registry)

        assertThat(editor.state.value.missing).isTrue()
        assertThat(editor.state.value.loading).isFalse()
    }
}
