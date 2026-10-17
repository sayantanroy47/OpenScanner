// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import app.openscanner.core.database.RecipeRunEntity
import app.openscanner.core.domain.recipe.PdfRecipeCodec
import app.openscanner.core.domain.recipe.RecipeLibrary
import app.openscanner.core.domain.recipe.RecipeProblem
import app.openscanner.core.domain.recipe.RecipeRunHistory
import app.openscanner.core.domain.recipe.RecipeStep
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test

/** The recipe list: the saved recipes, import, export, delete with Undo, and the recent runs. The library and the history are the real ones over an in-memory table. */
@OptIn(ExperimentalCoroutinesApi::class)
class RecipesViewModelTest {
    private lateinit var dao: FakeRecipeDao
    private lateinit var registry: app.openscanner.core.domain.recipe.RecipeStepRegistry
    private lateinit var library: RecipeLibrary
    private lateinit var history: RecipeRunHistory
    private lateinit var viewModel: RecipesViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        dao = FakeRecipeDao()
        registry = testRegistry()
        library = RecipeLibrary(dao, registry, TestDispatchers(eager = true))
        history = RecipeRunHistory(dao, registry)
        viewModel = RecipesViewModel(library, history)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun renameRecipe(name: String) = recipeNamed(name, RecipeStep("rename", JsonObject(mapOf("template" to JsonPrimitive("{title}")))))

    @Test
    fun `the saved recipes are listed by name`() = runTest {
        library.save(null, renameRecipe("Zeta"))
        library.save(null, renameRecipe("Alpha"))

        assertThat(viewModel.state.value.recipes.map { it.name }).containsExactly("Alpha", "Zeta").inOrder()
    }

    @Test
    fun `an imported file that is a valid recipe is stored and reported`() = runTest {
        val json = PdfRecipeCodec.encode(renameRecipe("Imported"))

        viewModel.onAction(RecipesAction.Import(json))

        assertThat(viewModel.state.value.message).isEqualTo(RecipesMessage.IMPORTED)
        assertThat(viewModel.state.value.recipes.map { it.name }).containsExactly("Imported")
    }

    @Test
    fun `an imported file that is not a recipe is stored by nothing and every problem is listed`() = runTest {
        viewModel.onAction(RecipesAction.Import("{\"schema\": \"something-else\", \"steps\": []}"))

        val state = viewModel.state.value
        assertThat(state.message).isEqualTo(RecipesMessage.IMPORT_REJECTED)
        assertThat(state.importProblems).contains(RecipeProblem.WrongSchema("something-else"))
        assertThat(state.importProblems).contains(RecipeProblem.NoName)
        assertThat(state.recipes).isEmpty()
    }

    @Test
    fun `a file that is not JSON is rejected as not a recipe`() = runTest {
        viewModel.onAction(RecipesAction.Import("not json at all"))

        assertThat(viewModel.state.value.importProblems).containsExactly(RecipeProblem.NotJson)
    }

    @Test
    fun `a file that could not be read is reported as unreadable`() = runTest {
        viewModel.onAction(RecipesAction.Import(null))

        assertThat(viewModel.state.value.message).isEqualTo(RecipesMessage.IMPORT_UNREADABLE)
        assertThat(viewModel.state.value.importProblems).isEmpty()
    }

    @Test
    fun `dismissing the problems clears them`() = runTest {
        viewModel.onAction(RecipesAction.Import("not json"))
        viewModel.onAction(RecipesAction.DismissProblems)

        assertThat(viewModel.state.value.importProblems).isEmpty()
    }

    @Test
    fun `a deleted recipe is removed, and Undo stores it again under its name`() = runTest {
        val id = library.save(null, renameRecipe("Keep me"))!!

        viewModel.onAction(RecipesAction.Delete(id))

        assertThat(viewModel.state.value.recipes).isEmpty()
        assertThat(viewModel.state.value.message).isEqualTo(RecipesMessage.DELETED)
        assertThat(viewModel.state.value.undoToken).isNotNull()

        viewModel.onAction(RecipesAction.UndoDelete)

        assertThat(viewModel.state.value.recipes.map { it.name }).containsExactly("Keep me")
        assertThat(viewModel.state.value.message).isEqualTo(RecipesMessage.RESTORED)
        assertThat(viewModel.state.value.undoToken).isNull()
    }

    @Test
    fun `Undo with nothing deleted does nothing`() = runTest {
        library.save(null, renameRecipe("Stays"))

        viewModel.onAction(RecipesAction.UndoDelete)

        assertThat(viewModel.state.value.recipes.map { it.name }).containsExactly("Stays")
        assertThat(viewModel.state.value.message).isNull()
    }

    @Test
    fun `a delete of a recipe that does not exist does nothing`() = runTest {
        viewModel.onAction(RecipesAction.Delete("no-such-id"))

        assertThat(viewModel.state.value.message).isNull()
        assertThat(viewModel.state.value.undoToken).isNull()
    }

    @Test
    fun `an export carries the recipe's JSON and a file name from its name`() = runTest {
        val id = library.save(null, renameRecipe("Monthly / report"))!!

        viewModel.onAction(RecipesAction.Export(id))

        val pending = viewModel.state.value.pendingExport
        assertThat(pending).isNotNull()
        assertThat(pending!!.fileName).isEqualTo("Monthly - report.json")
        val decoded = PdfRecipeCodec.decode(pending.text, registry)
        assertThat(decoded).isInstanceOf(app.openscanner.core.domain.recipe.RecipeImport.Imported::class.java)
    }

    @Test
    fun `each export gets a new token so the screen starts one save each time`() = runTest {
        val id = library.save(null, renameRecipe("Again"))!!

        viewModel.onAction(RecipesAction.Export(id))
        val first = viewModel.state.value.pendingExport!!.token
        viewModel.onAction(RecipesAction.ExportFinished(written = true))
        viewModel.onAction(RecipesAction.Export(id))

        assertThat(viewModel.state.value.pendingExport!!.token).isNotEqualTo(first)
    }

    @Test
    fun `a finished export that was written is reported and the pending file is released`() = runTest {
        val id = library.save(null, renameRecipe("Written"))!!
        viewModel.onAction(RecipesAction.Export(id))

        viewModel.onAction(RecipesAction.ExportFinished(written = true))

        assertThat(viewModel.state.value.pendingExport).isNull()
        assertThat(viewModel.state.value.message).isEqualTo(RecipesMessage.EXPORTED)
    }

    @Test
    fun `an export the person cancelled is released without a message`() = runTest {
        val id = library.save(null, renameRecipe("Cancelled"))!!
        viewModel.onAction(RecipesAction.Export(id))

        viewModel.onAction(RecipesAction.ExportFinished(written = false))

        assertThat(viewModel.state.value.pendingExport).isNull()
        assertThat(viewModel.state.value.message).isNull()
    }

    @Test
    fun `exporting a recipe that is not saved reports the export failed`() = runTest {
        viewModel.onAction(RecipesAction.Export("no-such-id"))

        assertThat(viewModel.state.value.message).isEqualTo(RecipesMessage.EXPORT_FAILED)
        assertThat(viewModel.state.value.pendingExport).isNull()
    }

    @Test
    fun `the recent runs are listed newest first with the name of their recipe`() = runTest {
        val json = PdfRecipeCodec.encode(renameRecipe("Batch"))
        dao.insertRun(RecipeRunEntity(id = "old", recipeJson = json, finished = true, createdAt = 1L, updatedAt = 1L))
        dao.insertRun(RecipeRunEntity(id = "new", recipeJson = json, finished = false, createdAt = 9L, updatedAt = 9L))

        val runs = viewModel.state.value.runs
        assertThat(runs.map { it.id }).containsExactly("new", "old").inOrder()
        assertThat(runs.first().recipeName).isEqualTo("Batch")
        assertThat(runs.first().finished).isFalse()
    }

    @Test
    fun `an export file name is a plain name with a json extension`() {
        assertThat(RecipesViewModel.exportFileName("Scan & sign")).isEqualTo("Scan - sign.json")
    }
}
