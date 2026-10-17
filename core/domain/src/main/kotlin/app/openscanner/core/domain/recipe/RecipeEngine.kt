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
    /** The library document the working file became, once it is published; null before that. */
    val publishedId: String? = null,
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

    /** Records the library document a finished working file became. A resumed run then never publishes the same file twice. */
    suspend fun markPublished(runId: String, documentId: String, publishedId: String)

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

    /**
     * Makes the working file a new library document titled [title], and returns its id. Null when that fails; the working file is then
     * left in place.
     */
    suspend fun publish(documentId: String, title: String, workFile: File): String?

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

    /**
     * Records a run and runs it to the end. [onItem] is told each document's record as it changes. [secret] is the password a step needs
     * (protect), held here for this call only and never written to the store.
     */
    suspend fun start(
        runId: String,
        recipe: PdfRecipe,
        documents: List<RecipeDocument>,
        secret: String? = null,
        onItem: suspend (RecipeItem) -> Unit = {},
    ): RecipeRunSummary {
        create(runId, recipe, documents)
        return execute(runId, secret, onItem)
    }

    /**
     * Continues a persisted run from where it stopped, or returns its summary when it has finished. Null when there is no such run. A
     * resumed run has no [secret] unless one is given again: a step that needs it then fails with its reason.
     */
    suspend fun resume(
        runId: String,
        secret: String? = null,
        onItem: suspend (RecipeItem) -> Unit = {},
    ): RecipeRunSummary? {
        val persisted = store.load(runId) ?: return null
        return if (persisted.finished) summary(persisted) else execute(runId, secret, onItem)
    }

    private suspend fun execute(runId: String, secret: String?, onItem: suspend (RecipeItem) -> Unit): RecipeRunSummary {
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
            runItem(runId, recipe, item, secret)
            onItem(store.load(runId)?.items?.firstOrNull { it.documentId == item.documentId } ?: item)
        }
        store.finish(runId)
        return summary(store.load(runId) ?: persisted)
    }

    /**
     * One document: the steps that work on its file, then the publish, then the steps that act on the published document. The steps
     * are in that order in the recipe: every step whose executor is [RecipeStepExecutor.afterPublish] comes after the publish, and the
     * rest come before it. Progress is written after each step and after the publish, so a resumed run continues from the step it was on
     * and does not publish the same file twice.
     */
    private suspend fun runItem(runId: String, recipe: PdfRecipe, item: RecipeItem, secret: String?) {
        val work = files.workFile(runId, item.documentId)
        store.markRunning(runId, item.documentId)
        val firstAfterPublish = recipe.steps.indexOfFirst { registry.executorOrNull(it.type)?.afterPublish == true }
            .let { if (it < 0) recipe.steps.size else it }
        var title = item.title
        var completed = item.completedSteps
        var publishedId = item.publishedId
        if (publishedId == null) {
            if (completed == 0) {
                if (!stageOrFail(runId, item, work)) return
            } else if (!work.isFile) {
                store.markFailed(runId, item.documentId, failedStep = null, reasonKey = REASON_WORK_FILE_MISSING)
                return
            }
            for (index in completed until firstAfterPublish) {
                val step = recipe.steps[index]
                val outcome = runStep(step, StepContext(item.documentId, title, work, secret))
                when {
                    outcome == null -> {
                        files.discard(work)
                        store.markFailed(runId, item.documentId, failedStep = step.type, reasonKey = REASON_UNKNOWN_STEP)
                        return
                    }
                    outcome is StepOutcome.Succeeded -> {
                        title = outcome.title?.takeIf { it.isNotBlank() } ?: title
                        completed = index + 1
                        store.recordStep(runId, item.documentId, completed, title)
                    }
                    outcome is StepOutcome.Failed -> {
                        files.discard(work)
                        store.markFailed(runId, item.documentId, failedStep = step.type, reasonKey = outcome.reasonKey)
                        return
                    }
                }
            }
            publishedId = guarded { files.publish(item.documentId, title, work) }
            if (publishedId == null) {
                store.markFailed(runId, item.documentId, failedStep = null, reasonKey = REASON_PUBLISH_FAILED)
                return
            }
            store.markPublished(runId, item.documentId, publishedId)
        }
        val target = publishedId ?: run {
            store.markFailed(runId, item.documentId, failedStep = null, reasonKey = REASON_PUBLISH_FAILED)
            return
        }
        for (index in completed until recipe.steps.size) {
            val step = recipe.steps[index]
            val outcome = runStep(step, StepContext(target, title, work, secret))
            when {
                outcome == null || outcome is StepOutcome.Failed -> {
                    // The document is published already: a failed send ends this record, not the document.
                    val reason = (outcome as? StepOutcome.Failed)?.reasonKey ?: REASON_UNKNOWN_STEP
                    store.markFailed(runId, item.documentId, failedStep = step.type, reasonKey = reason)
                    return
                }
                outcome is StepOutcome.Succeeded -> {
                    completed = index + 1
                    store.recordStep(runId, item.documentId, completed, title)
                }
            }
        }
        store.markDone(runId, item.documentId)
    }

    /** Runs one step. Null when no executor has the step's type; an exception is a failure of the step, not of the batch. */
    private suspend fun runStep(step: RecipeStep, context: StepContext): StepOutcome? {
        val executor = registry.executorOrNull(step.type) ?: return null
        return try {
            executor.run(context, step.params)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            StepOutcome.Failed(REASON_STEP_FAILED)
        }
    }

    /** A file operation whose exception is a failure, not a stop; a cancellation still stops the run. */
    private suspend fun <T> guarded(operation: suspend () -> T?): T? = try {
        operation()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Exception) {
        null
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
