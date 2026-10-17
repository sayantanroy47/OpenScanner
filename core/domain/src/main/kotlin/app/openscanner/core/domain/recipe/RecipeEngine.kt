// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import kotlinx.coroutines.CancellationException
import java.io.File

/** A document a recipe runs on: its library id, the file it reads from, and its title. */
data class RecipeDocument(
    val documentId: String,
    val sourcePath: String,
    val title: String,
)

/** Where one document is in a run. [completedSteps] is how many steps finished, which is where a resumed run continues. */
enum class RecipeItemState { QUEUED, RUNNING, DONE, FAILED }

/** One document's record in a run: its state, progress and, when it failed, the step and the reason. */
data class RecipeItem(
    val documentId: String,
    val sourcePath: String,
    val title: String,
    val state: RecipeItemState,
    val completedSteps: Int,
    val failedStep: String? = null,
    val reasonKey: String? = null,
)

/** A run as it was persisted: its recipe as JSON, whether every document has been handled, and each document's record. */
data class PersistedRecipeRun(
    val id: String,
    val recipeJson: String,
    val finished: Boolean,
    val items: List<RecipeItem>,
)

/**
 * The run's memory, kept across a process death (phase 5.5, FR-WFL-003: a batch that is killed resumes where it stopped). The
 * engine writes every change through this before it moves on, so a resumed run never repeats a document that is done.
 */
interface RecipeRunStore {
    suspend fun create(runId: String, recipeJson: String, items: List<RecipeItem>)

    suspend fun load(runId: String): PersistedRecipeRun?

    suspend fun markRunning(runId: String, documentId: String)

    /** Records that [completedSteps] steps of the document are done, and the title it has so far. */
    suspend fun recordStep(runId: String, documentId: String, completedSteps: Int, title: String)

    suspend fun markDone(runId: String, documentId: String)

    suspend fun markFailed(runId: String, documentId: String, failedStep: String?, reasonKey: String)

    suspend fun finish(runId: String)
}

/** The files a run moves: a working copy per document, and the result a finished document becomes. */
interface RecipeFiles {
    /** The working file of one document in one run. It is the same path on every call, so a resumed run finds it. */
    fun workFile(runId: String, documentId: String): File

    /** Copies the source into [workFile]. False when the source cannot be read. */
    suspend fun stage(sourcePath: String, workFile: File): Boolean

    /** Makes the working file a library document titled [title]. False when that fails; the working file is then left in place. */
    suspend fun publish(documentId: String, title: String, workFile: File): Boolean

    /** Removes a working file that will not be published. */
    suspend fun discard(workFile: File)
}

/** What a run reports: each document's final record, in the order the run handles them. */
data class RecipeRunSummary(
    val runId: String,
    val items: List<RecipeItem>,
    val finished: Boolean,
) {
    val succeeded: Int get() = items.count { it.state == RecipeItemState.DONE }
    val failed: Int get() = items.count { it.state == RecipeItemState.FAILED }
}

/**
 * Runs a recipe over a batch of documents (phase 5.5, FR-WFL-003).
 *
 * The documents run one at a time, so memory stays flat (ARD 13.6), and the steps of one document run in order. A step that fails
 * ends that document and no other: the batch goes on and the failure is in the document's record. An exception from a step is a
 * failure of that step too, except a cancellation, which stops the run and leaves its progress in the store. An [Error] (a process
 * being killed, an out-of-memory) is not caught here at all, so a resume picks the document up at the step that was running.
 */
class RecipeEngine(
    private val registry: RecipeStepRegistry,
    private val store: RecipeRunStore,
    private val files: RecipeFiles,
) {
    /**
     * Records a new run of [recipe] over [documents], without running it. The batch worker runs it later through [resume], so a run
     * that is queued survives a restart before it has started.
     */
    suspend fun create(runId: String, recipe: PdfRecipe, documents: List<RecipeDocument>) {
        require(documents.isNotEmpty()) { "a recipe needs at least one document" }
        store.create(
            runId,
            PdfRecipeCodec.encode(recipe),
            documents.map { RecipeItem(it.documentId, it.sourcePath, it.title, RecipeItemState.QUEUED, completedSteps = 0) },
        )
    }

    /** Records a run and runs it to the end. [onItem] is told each document's record as it changes. */
    suspend fun start(
        runId: String,
        recipe: PdfRecipe,
        documents: List<RecipeDocument>,
        onItem: suspend (RecipeItem) -> Unit = {},
    ): RecipeRunSummary {
        create(runId, recipe, documents)
        return execute(runId, onItem)
    }

    /** Continues a persisted run from where it stopped, or returns its summary when it has finished. Null when there is no such run. */
    suspend fun resume(runId: String, onItem: suspend (RecipeItem) -> Unit = {}): RecipeRunSummary? {
        val persisted = store.load(runId) ?: return null
        return if (persisted.finished) summary(persisted) else execute(runId, onItem)
    }

    private suspend fun execute(runId: String, onItem: suspend (RecipeItem) -> Unit): RecipeRunSummary {
        val persisted = store.load(runId) ?: return RecipeRunSummary(runId, emptyList(), finished = false)
        val recipe = when (val imported = PdfRecipeCodec.decode(persisted.recipeJson, registry)) {
            is RecipeImport.Imported -> imported.recipe
            is RecipeImport.Rejected -> {
                // The recipe was stored by this app, so this only happens when a step it used no longer exists. Each unfinished
                // document is failed with the reason, rather than the run silently doing nothing.
                persisted.items.filter { it.state != RecipeItemState.DONE && it.state != RecipeItemState.FAILED }.forEach { item ->
                    store.markFailed(runId, item.documentId, failedStep = null, reasonKey = REASON_RECIPE_UNREADABLE)
                }
                store.finish(runId)
                return summary(store.load(runId) ?: persisted)
            }
        }
        for (item in persisted.items) {
            if (item.state == RecipeItemState.DONE || item.state == RecipeItemState.FAILED) continue
            runItem(runId, recipe, item)
            onItem(store.load(runId)?.items?.firstOrNull { it.documentId == item.documentId } ?: item)
        }
        store.finish(runId)
        return summary(store.load(runId) ?: persisted)
    }

    private suspend fun runItem(runId: String, recipe: PdfRecipe, item: RecipeItem) {
        val work = files.workFile(runId, item.documentId)
        store.markRunning(runId, item.documentId)
        if (item.completedSteps == 0) {
            if (!stageOrFail(runId, item, work)) return
        } else if (!work.isFile) {
            store.markFailed(runId, item.documentId, failedStep = null, reasonKey = REASON_WORK_FILE_MISSING)
            return
        }
        var title = item.title
        for (index in item.completedSteps until recipe.steps.size) {
            val step = recipe.steps[index]
            val executor = registry.executorOrNull(step.type)
            if (executor == null) {
                files.discard(work)
                store.markFailed(runId, item.documentId, failedStep = step.type, reasonKey = REASON_UNKNOWN_STEP)
                return
            }
            val outcome = try {
                executor.run(StepContext(item.documentId, title, work), step.params)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                StepOutcome.Failed(REASON_STEP_FAILED)
            }
            when (outcome) {
                is StepOutcome.Succeeded -> {
                    title = outcome.title?.takeIf { it.isNotBlank() } ?: title
                    store.recordStep(runId, item.documentId, index + 1, title)
                }
                is StepOutcome.Failed -> {
                    files.discard(work)
                    store.markFailed(runId, item.documentId, failedStep = step.type, reasonKey = outcome.reasonKey)
                    return
                }
            }
        }
        val published = try {
            files.publish(item.documentId, title, work)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            false
        }
        if (published) {
            store.markDone(runId, item.documentId)
        } else {
            store.markFailed(runId, item.documentId, failedStep = null, reasonKey = REASON_PUBLISH_FAILED)
        }
    }

    private suspend fun stageOrFail(runId: String, item: RecipeItem, work: File): Boolean {
        val staged = try {
            files.stage(item.sourcePath, work)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            false
        }
        if (!staged) store.markFailed(runId, item.documentId, failedStep = null, reasonKey = REASON_STAGE_FAILED)
        return staged
    }

    private fun summary(persisted: PersistedRecipeRun): RecipeRunSummary =
        RecipeRunSummary(persisted.id, persisted.items, persisted.finished)

    companion object {
        const val REASON_STEP_FAILED = "recipe_step_failed"
        const val REASON_UNKNOWN_STEP = "recipe_unknown_step"
        const val REASON_STAGE_FAILED = "recipe_source_unreadable"
        const val REASON_WORK_FILE_MISSING = "recipe_work_file_missing"
        const val REASON_PUBLISH_FAILED = "recipe_publish_failed"
        const val REASON_RECIPE_UNREADABLE = "recipe_unreadable"
    }
}
