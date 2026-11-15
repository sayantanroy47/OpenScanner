// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import app.openscanner.core.domain.recipe.RecipeLibrary
import app.openscanner.core.domain.rules.AutomationRunIds
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.TagId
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
 * "Run on…" (R.7): the summary it shows, the password a Protect step needs, and what starting does. An automation that makes copies
 * is recorded with the run host (queued without a password, held in the app's scope with one); one that changes documents in place
 * runs through the engine at once. Nothing here runs a step: the host and the engine are recorded.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecipeRunSetupViewModelTest {
    private lateinit var library: RecipeLibrary
    private lateinit var host: RecordingRunHost
    private lateinit var inPlace: RecordingInPlaceRuns
    private lateinit var documents: FakeRecipeDocuments

    private val smaller = Automation(
        id = AutomationId("smaller"),
        name = "Smaller",
        trigger = AutomationTrigger.Manual,
        steps = listOf(
            AutomationStep.FileStep("compress", JsonObject(mapOf("maxDpi" to JsonPrimitive(150), "jpegQuality" to JsonPrimitive(70)))),
        ),
    )
    private val lock = smaller.copy(id = AutomationId("lock"), name = "Lock", steps = listOf(AutomationStep.FileStep("protect")))
    private val tag = smaller.copy(id = AutomationId("tag"), name = "Tax", steps = listOf(AutomationStep.AddTags(listOf(TagId("t")))))

    @Before
    fun setUp() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val store = InMemoryRuleStore()
        listOf(smaller, lock, tag).forEach { store.save(it) }
        library = RecipeLibrary(store, testRegistry())
        host = RecordingRunHost()
        inPlace = RecordingInPlaceRuns()
        documents = FakeRecipeDocuments(
            titles = mapOf("d1" to "One", "d2" to "Two", "scan" to "A scan"),
            files = mapOf("d1" to File("/library/d1.pdf"), "d2" to File("/library/d2.pdf")),
            exports = mapOf("scan" to File("/cache/exports/scan.pdf")),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(id: String, documentIds: List<String>) = RecipeRunSetupViewModel(
        recipeId = id,
        documentIds = documentIds,
        library = library,
        documents = documents,
        host = host,
        inPlace = inPlace,
    )

    @Test
    fun `a copy takes the PDFs and the scans, and leaves out only the documents the library does not have`() = runTest {
        val state = viewModel("smaller", listOf("d1", "d2", "scan", "gone")).state.value

        assertThat(state.loading).isFalse()
        assertThat(state.recipeName).isEqualTo("Smaller")
        assertThat(state.makesCopies).isTrue()
        assertThat(state.chosen).isEqualTo(4)
        assertThat(state.runnable).isEqualTo(3)
        assertThat(state.skipped).isEqualTo(1)
        assertThat(state.needsPassword).isFalse()
    }

    @Test
    fun `starting a copy with no password records it under its automation and queues it`() = runTest {
        val viewModel = viewModel("smaller", listOf("d1", "d2"))

        viewModel.onAction(RecipeRunSetupAction.Start)

        val (runId, runDocuments) = host.created.single()
        assertThat(AutomationRunIds.automationOf(runId)).isEqualTo(AutomationId("smaller"))
        assertThat(runDocuments.map { it.documentId }).containsExactly("d1", "d2").inOrder()
        assertThat(runDocuments.map { it.sourcePath })
            .containsExactly(File("/library/d1.pdf").absolutePath, File("/library/d2.pdf").absolutePath)
            .inOrder()
        assertThat(host.queued).containsExactly(runId)
        assertThat(viewModel.state.value.startedRunId).isEqualTo(runId)
        assertThat(inPlace.ran).isEmpty()
    }

    @Test
    fun `once the screen has opened the run, the start is not repeated`() = runTest {
        val viewModel = viewModel("smaller", listOf("d1"))
        viewModel.onAction(RecipeRunSetupAction.Start)

        viewModel.onAction(RecipeRunSetupAction.StartConsumed)

        assertThat(viewModel.state.value.startedRunId).isNull()
        assertThat(host.created).hasSize(1)
    }

    @Test
    fun `Protect needs a password, which is held in the app's scope and then cleared`() = runTest {
        val viewModel = viewModel("lock", listOf("d1"))
        assertThat(viewModel.state.value.needsPassword).isTrue()
        viewModel.onAction(RecipeRunSetupAction.Start)
        assertThat(viewModel.state.value.passwordMissing).isTrue()
        assertThat(host.created).isEmpty()

        viewModel.onAction(RecipeRunSetupAction.SetPassword("open-sesame"))
        assertThat(viewModel.state.value.passwordMissing).isFalse()
        viewModel.onAction(RecipeRunSetupAction.Start)

        val runId = host.created.single().first
        assertThat(host.secreted).containsExactly(runId to "open-sesame")
        assertThat(host.queued).isEmpty()
        assertThat(viewModel.state.value.password).isEmpty()
    }

    @Test
    fun `a scan is exported to a PDF for the run, and the run takes that file`() = runTest {
        val viewModel = viewModel("smaller", listOf("scan"))
        assertThat(viewModel.state.value.runnable).isEqualTo(1)

        viewModel.onAction(RecipeRunSetupAction.Start)

        val (_, runDocuments) = host.created.single()
        assertThat(runDocuments.map { it.documentId }).containsExactly("scan")
        assertThat(runDocuments.single().sourcePath).isEqualTo(File("/cache/exports/scan.pdf").absolutePath)
    }

    @Test
    fun `a copy of a document the library does not have starts nothing and says so`() = runTest {
        val viewModel = viewModel("smaller", listOf("gone"))
        assertThat(viewModel.state.value.runnable).isEqualTo(0)

        viewModel.onAction(RecipeRunSetupAction.Start)

        assertThat(viewModel.state.value.noDocuments).isTrue()
        assertThat(host.created).isEmpty()
        // The run id was allocated before the check, so its copies (made for it, if any) are given back now.
        assertThat(documents.released).hasSize(1)
    }

    @Test
    fun `an automation that changes documents in place runs on any document through the engine`() = runTest {
        val viewModel = viewModel("tag", listOf("d1", "scan"))
        assertThat(viewModel.state.value.makesCopies).isFalse()
        assertThat(viewModel.state.value.runnable).isEqualTo(2)

        viewModel.onAction(RecipeRunSetupAction.Start)

        assertThat(inPlace.ran).containsExactly(AutomationId("tag") to listOf(DocumentId("d1"), DocumentId("scan")))
        assertThat(host.created).isEmpty()
        assertThat(viewModel.state.value.ranInPlace).isEqualTo(2)
    }

    @Test
    fun `with no documents chosen, the recent ones are offered and the picked ones run`() = runTest {
        val viewModel = viewModel("smaller", emptyList())
        val offered = viewModel.state.value
        assertThat(offered.choosing).isTrue()
        assertThat(offered.recent.map { it.id }).containsExactly("d1", "d2", "scan")
        assertThat(offered.recent.first { it.id == "scan" }.copyable).isTrue()
        assertThat(offered.runnable).isEqualTo(0)

        viewModel.onAction(RecipeRunSetupAction.Toggle("d2"))
        assertThat(viewModel.state.value.runnable).isEqualTo(1)
        viewModel.onAction(RecipeRunSetupAction.Start)

        assertThat(host.created.single().second.map { it.documentId }).containsExactly("d2")
    }

    @Test
    fun `an automation that is no longer saved opens as missing and starts nothing`() = runTest {
        val viewModel = viewModel("gone", listOf("d1"))

        assertThat(viewModel.state.value.missing).isTrue()
        viewModel.onAction(RecipeRunSetupAction.Start)
        assertThat(host.created).isEmpty()
    }
}
