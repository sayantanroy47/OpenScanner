// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import app.openscanner.core.domain.recipe.PdfRecipe
import app.openscanner.core.domain.recipe.RecipeLibrary
import app.openscanner.core.domain.recipe.RecipeStep
import app.openscanner.core.domain.recipe.steps.ProtectStepExecutor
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
import java.io.File

/**
 * The start of a batch: the summary the setup shows, the password a protect step needs, and what starting does. The run host is recorded,
 * not run, so each test sees exactly what the setup asked for: a queued run without a password, and a run with one held in the app's scope.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecipeRunSetupViewModelTest {
    private lateinit var library: RecipeLibrary
    private lateinit var host: RecordingRunHost
    private lateinit var documents: FakeRecipeDocuments
    private var renameId: String = ""
    private var protectId: String = ""

    @Before
    fun setUp() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val registry = testRegistry()
        library = RecipeLibrary(FakeRecipeDao(), registry, TestDispatchers(eager = true))
        host = RecordingRunHost()
        documents = FakeRecipeDocuments(
            titles = mapOf("d1" to "One", "d2" to "Two", "scan" to "A scan"),
            files = mapOf("d1" to File("/library/d1.pdf"), "d2" to File("/library/d2.pdf")),
        )
        renameId = library.save(
            null,
            recipeNamed("Titles", RecipeStep("rename", JsonObject(mapOf("template" to JsonPrimitive("{title}"))))),
        )!!
        protectId = library.save(
            null,
            recipeNamed("Lock", RecipeStep(ProtectStepExecutor.TYPE, JsonObject(emptyMap()))),
        )!!
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(recipeId: String, documentIds: List<String>) =
        RecipeRunSetupViewModel(recipeId = recipeId, documentIds = documentIds, library = library, documents = documents, host = host)

    @Test
    fun `the summary counts the PDFs the batch takes and the documents it leaves out`() = runTest {
        val viewModel = viewModel(renameId, listOf("d1", "d2", "scan"))

        val state = viewModel.state.value
        assertThat(state.loading).isFalse()
        assertThat(state.recipeName).isEqualTo("Titles")
        assertThat(state.stepCount).isEqualTo(1)
        assertThat(state.chosen).isEqualTo(3)
        assertThat(state.runnable).isEqualTo(2)
        assertThat(state.skipped).isEqualTo(1)
        assertThat(state.needsPassword).isFalse()
    }

    @Test
    fun `a repeated document is counted once`() = runTest {
        val state = viewModel(renameId, listOf("d1", "d1")).state.value

        assertThat(state.chosen).isEqualTo(1)
        assertThat(state.runnable).isEqualTo(1)
    }

    @Test
    fun `starting a batch with no password records it and queues it for the background`() = runTest {
        val viewModel = viewModel(renameId, listOf("d1", "d2"))

        viewModel.onAction(RecipeRunSetupAction.Start)

        assertThat(host.created).hasSize(1)
        val (runId, runDocuments) = host.created.single()
        assertThat(runDocuments.map { it.documentId }).containsExactly("d1", "d2").inOrder()
        // The run records each file's absolute path, which is spelled with the platform's own root and separators.
        assertThat(runDocuments.map { it.sourcePath })
            .containsExactly(File("/library/d1.pdf").absolutePath, File("/library/d2.pdf").absolutePath)
            .inOrder()
        assertThat(host.queued).containsExactly(runId)
        assertThat(host.secreted).isEmpty()
        assertThat(viewModel.state.value.startedRunId).isEqualTo(runId)
    }

    @Test
    fun `once the screen has opened the run, the start is not repeated`() = runTest {
        val viewModel = viewModel(renameId, listOf("d1"))
        viewModel.onAction(RecipeRunSetupAction.Start)

        viewModel.onAction(RecipeRunSetupAction.StartConsumed)

        assertThat(viewModel.state.value.startedRunId).isNull()
        assertThat(host.created).hasSize(1)
    }

    @Test
    fun `a recipe with a protect step needs a password before it starts`() = runTest {
        val viewModel = viewModel(protectId, listOf("d1"))
        assertThat(viewModel.state.value.needsPassword).isTrue()

        viewModel.onAction(RecipeRunSetupAction.Start)

        assertThat(viewModel.state.value.passwordMissing).isTrue()
        assertThat(host.created).isEmpty()
        assertThat(host.queued).isEmpty()
    }

    @Test
    fun `a protected run is held in the app's scope with its password, not queued, and the password is cleared`() = runTest {
        val viewModel = viewModel(protectId, listOf("d1"))
        viewModel.onAction(RecipeRunSetupAction.SetPassword("open-sesame"))

        viewModel.onAction(RecipeRunSetupAction.Start)

        val runId = host.created.single().first
        assertThat(host.secreted).containsExactly(runId to "open-sesame")
        assertThat(host.queued).isEmpty()
        assertThat(viewModel.state.value.password).isEmpty()
        assertThat(viewModel.state.value.startedRunId).isEqualTo(runId)
    }

    @Test
    fun `typing the password clears the request for one`() = runTest {
        val viewModel = viewModel(protectId, listOf("d1"))
        viewModel.onAction(RecipeRunSetupAction.Start)
        assertThat(viewModel.state.value.passwordMissing).isTrue()

        viewModel.onAction(RecipeRunSetupAction.SetPassword("x"))

        assertThat(viewModel.state.value.passwordMissing).isFalse()
    }

    @Test
    fun `a batch with no PDF to run on starts nothing and says so`() = runTest {
        val viewModel = viewModel(renameId, listOf("scan"))
        assertThat(viewModel.state.value.runnable).isEqualTo(0)

        viewModel.onAction(RecipeRunSetupAction.Start)

        assertThat(viewModel.state.value.noDocuments).isTrue()
        assertThat(host.created).isEmpty()
        assertThat(host.queued).isEmpty()
    }

    @Test
    fun `a recipe that is no longer saved opens as missing and starts nothing`() = runTest {
        val viewModel = viewModel("gone", listOf("d1"))

        assertThat(viewModel.state.value.missing).isTrue()
        viewModel.onAction(RecipeRunSetupAction.Start)
        assertThat(host.created).isEmpty()
    }
}
