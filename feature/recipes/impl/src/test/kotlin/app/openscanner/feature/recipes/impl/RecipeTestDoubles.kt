// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import app.openscanner.core.data.rules.RuleStore
import app.openscanner.core.database.RecipeDao
import app.openscanner.core.database.RecipeEntity
import app.openscanner.core.database.RecipeRunEntity
import app.openscanner.core.database.RecipeRunItemEntity
import app.openscanner.core.domain.recipe.PdfRecipe
import app.openscanner.core.domain.recipe.RecipeDocument
import app.openscanner.core.domain.recipe.RecipeRunHost
import app.openscanner.core.domain.recipe.RecipeStepRegistry
import app.openscanner.core.domain.recipe.steps.CompressStepExecutor
import app.openscanner.core.domain.recipe.steps.PageNumbersStepExecutor
import app.openscanner.core.domain.recipe.steps.ProtectStepExecutor
import app.openscanner.core.domain.recipe.steps.RenameStepExecutor
import app.openscanner.core.domain.recipe.steps.WatermarkStepExecutor
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfInPlaceResult
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfTextLine
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.io.File
import kotlin.time.Instant

/**
 * A recipe table kept in memory, with the same rules the Room queries have: recipes by name, runs newest first, a run's items by position.
 * Its flows are the real observers of the run screens, so a test sees each change as the screen would.
 */
class FakeRecipeDao : RecipeDao {
    private val recipes = MutableStateFlow<Map<String, RecipeEntity>>(emptyMap())
    private val runs = MutableStateFlow<Map<String, RecipeRunEntity>>(emptyMap())
    private val items = MutableStateFlow<List<RecipeRunItemEntity>>(emptyList())

    override fun observeRecipes(): Flow<List<RecipeEntity>> = recipes.map { map -> map.values.sortedBy { it.name } }

    override suspend fun recipe(id: String): RecipeEntity? = recipes.value[id]

    override suspend fun upsertRecipe(recipe: RecipeEntity) {
        recipes.value = recipes.value + (recipe.id to recipe)
    }

    override suspend fun deleteRecipe(id: String) {
        recipes.value = recipes.value - id
    }

    override suspend fun insertRun(run: RecipeRunEntity) {
        runs.value = runs.value + (run.id to run)
    }

    override suspend fun run(id: String): RecipeRunEntity? = runs.value[id]

    override fun observeRuns(): Flow<List<RecipeRunEntity>> = runs.map { map -> map.values.sortedByDescending { it.createdAt } }

    override fun observeRun(id: String): Flow<RecipeRunEntity?> = runs.map { map -> map[id] }

    override fun observeItems(runId: String): Flow<List<RecipeRunItemEntity>> =
        items.map { list -> list.filter { it.runId == runId }.sortedBy { it.position } }

    override suspend fun setRunFinished(id: String, finished: Boolean, now: Long) {
        runs.value[id]?.let { run ->
            runs.value = runs.value + (id to run.copy(finished = finished, updatedAt = now))
        }
    }

    override suspend fun deleteRun(id: String) {
        runs.value = runs.value - id
        items.value = items.value.filterNot { it.runId == id }
    }

    override suspend fun insertItems(items: List<RecipeRunItemEntity>) {
        this.items.value = this.items.value + items
    }

    override suspend fun items(runId: String): List<RecipeRunItemEntity> =
        items.value.filter { it.runId == runId }.sortedBy { it.position }

    override suspend fun setItemState(runId: String, documentId: String, state: String, failedStep: String?, reasonKey: String?) {
        update(runId, documentId) { it.copy(state = state, failedStep = failedStep, reasonKey = reasonKey) }
    }

    override suspend fun setItemPublished(runId: String, documentId: String, publishedId: String) {
        update(runId, documentId) { it.copy(publishedId = publishedId) }
    }

    override suspend fun setItemProgress(runId: String, documentId: String, completedSteps: Int, title: String) {
        update(runId, documentId) { it.copy(completedSteps = completedSteps, title = title) }
    }

    private fun update(runId: String, documentId: String, change: (RecipeRunItemEntity) -> RecipeRunItemEntity) {
        items.value = items.value.map { if (it.runId == runId && it.documentId == documentId) change(it) else it }
    }
}

/** The steps the recipe tests build the registry from. Their writer is never asked to write: the ViewModels only check and store recipes. */
fun testRegistry(): RecipeStepRegistry {
    val unused = UnusedPdfEditor()
    return RecipeStepRegistry(
        listOf(
            CompressStepExecutor(unused),
            RenameStepExecutor(),
            ProtectStepExecutor(unused),
            PageNumbersStepExecutor(unused) { null },
            WatermarkStepExecutor(unused) { null },
        ),
    )
}

/** A recipe with the given steps, as the editor would store it. */
fun recipeNamed(
    name: String,
    vararg steps: app.openscanner.core.domain.recipe.RecipeStep,
): PdfRecipe = PdfRecipe(name = name, steps = steps.toList())

/** The library's documents: each id with its title, and the PDF file of those that have one. */
class FakeRecipeDocuments(
    private val titles: Map<String, String>,
    private val files: Map<String, File>,
    /** The PDF each scan exports to for a run, by id; a scan not listed cannot be exported. */
    private val exports: Map<String, File> = emptyMap(),
) : RecipeDocuments {
    override suspend fun document(id: DocumentId): Document? = titles[id.value]?.let {
        Document(
            id = id,
            kind = if (files.containsKey(id.value)) DocumentKind.PDF else DocumentKind.SCAN,
            title = it,
            createdAt = Instant.fromEpochMilliseconds(0),
            updatedAt = Instant.fromEpochMilliseconds(0),
        )
    }

    override suspend fun pdfFile(id: DocumentId): File? = files[id.value]

    override suspend fun sourceFor(id: DocumentId, runId: String): File? = files[id.value] ?: exports[id.value]

    /** The runs whose copies were given back, in order. */
    val released = mutableListOf<String>()

    override suspend fun release(runId: String) {
        released += runId
    }

    override suspend fun recent(limit: Int): List<Document> = titles.keys.mapNotNull { document(DocumentId(it)) }.take(limit)
}

/** The automations kept in memory, in the order saved; the log is not used by the run tests. */
class InMemoryRuleStore : RuleStore {
    private val automations = MutableStateFlow<List<Automation>>(emptyList())

    override fun observeAutomations(): Flow<List<Automation>> = automations

    override suspend fun automations(): List<Automation> = automations.value

    override suspend fun automation(id: AutomationId): Automation? = automations.value.firstOrNull { it.id == id }

    override suspend fun save(automation: Automation) {
        val current = automations.value
        automations.value = if (current.any { it.id == automation.id }) {
            current.map { if (it.id == automation.id) automation else it }
        } else {
            current + automation
        }
    }

    override suspend fun delete(id: AutomationId) {
        automations.value = automations.value.filterNot { it.id == id }
    }

    override suspend fun reorder(ids: List<AutomationId>) {
        val listed = ids.mapNotNull { id -> automations.value.firstOrNull { it.id == id } }
        automations.value = listed + automations.value.filterNot { it in listed }
    }

    override suspend fun markRun(id: AutomationId, at: Long) {
        automations.value = automations.value.map { if (it.id == id) it.copy(lastRunAt = at) else it }
    }

    override suspend fun append(entry: RuleLogEntry): Long = -1

    override suspend fun updateEntry(entry: RuleLogEntry) = Unit

    override suspend fun removeEntry(id: Long) = Unit

    override suspend fun entry(id: Long): RuleLogEntry? = null

    override suspend fun entries(limit: Int): List<RuleLogEntry> = emptyList()

    override fun observeEntries(limit: Int): Flow<List<RuleLogEntry>> = MutableStateFlow(emptyList())

    override suspend fun hasEntry(ruleId: RuleId, documentId: DocumentId, eventKey: String): Boolean = false
}

/** Records the in-place runs asked for, and says each acted on every document. */
class RecordingInPlaceRuns : InPlaceRuns {
    val ran = mutableListOf<Pair<AutomationId, List<DocumentId>>>()

    override suspend fun run(automation: Automation, documentIds: List<DocumentId>): Int {
        ran += automation.id to documentIds
        return documentIds.size
    }
}

/** A run host that records what it was asked to do, in order, and never runs anything. */
class RecordingRunHost : RecipeRunHost {
    val created = mutableListOf<Pair<String, List<RecipeDocument>>>()
    val queued = mutableListOf<String>()
    val secreted = mutableListOf<Pair<String, String>>()

    override suspend fun create(runId: String, recipe: PdfRecipe, documents: List<RecipeDocument>) {
        created += runId to documents
    }

    override fun queue(runId: String) {
        queued += runId
    }

    override fun runWithSecret(runId: String, secret: String) {
        secreted += runId to secret
    }
}

/** A writer for tests that must never reach a file: every call is a test failure. */
class UnusedPdfEditor : PdfEditor {
    override suspend fun inspect(path: String, password: String?): PdfOpenResult = error("the test does not read a PDF")

    override suspend fun assemble(assembly: PdfAssembly): PdfWriteResult = error("the test does not write a PDF")

    override suspend fun editInPlace(path: String, password: String?, pages: List<PdfSourcePage>): PdfInPlaceResult =
        error("the test does not edit a PDF")

    override suspend fun images(path: String, password: String?): PdfReadResult<List<PdfImageInfo>> = error("the test does not read a PDF")

    override suspend fun textLines(path: String, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>> =
        error("the test does not read a PDF")

    override suspend fun editContent(path: String, password: String?, edits: List<PdfContentEdit>): PdfContentResult =
        error("the test does not edit a PDF")
}
