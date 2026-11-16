// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import app.openscanner.core.domain.export.RunSourcePdfs
import app.openscanner.core.domain.naming.NamingFacts
import app.openscanner.core.domain.rules.RuleDocuments
import app.openscanner.core.domain.rules.RulePlanner
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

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
     * left in place. The id is derived from the run and the document, so a publish repeated after a process death finds the document
     * the first one made and does not make a second.
     */
    suspend fun publish(runId: String, documentId: String, title: String, workFile: File): String?

    /** The library document this run's publish of [documentId] made, when it made one; null when it has not. */
    suspend fun publishedIdIfMade(runId: String, documentId: String): String?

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
    /** The library the naming facts of a document are read from. Null when the engine runs without one: a Rename step then sees only the title. */
    private val library: RuleDocuments? = null,
    /**
     * The copies a run made of scans (X7-011). A run that ends gives them back, so they do not wait for the weekly sweep. Null when the
     * engine runs without them, and the sweep removes them.
     */
    private val sources: RunSourcePdfs? = null,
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

    /** How far run [runId] has got: the documents handled (done or failed) and the total, or null when there is no such run. */
    suspend fun progressOf(runId: String): Pair<Int, Int>? = store.load(runId)?.let { run ->
        run.items.count { it.state == RecipeItemState.DONE || it.state == RecipeItemState.FAILED } to run.items.size
    }

    /**
     * True while run [runId] is being continued by a caller in this process, such as a run started with its password. A background
     * worker that finds such a run waits for it, rather than continuing it without the password under the caller's feet.
     */
    fun isRunningHere(runId: String): Boolean = synchronized(runLocks) { runLocks[runId]?.isLocked == true }

    /**
     * Ends run [runId] when the background worker has given up on it: each document not yet done or failed is failed with [reasonKey],
     * and the run is finished. Without this a run the worker could not complete stayed in progress for ever, with its documents
     * shown as running. Nothing is run and no file is touched here.
     */
    suspend fun abandon(runId: String, reasonKey: String) {
        val lock = synchronized(runLocks) { runLocks.getOrPut(runId) { Mutex() } }
        lock.withLock {
            val persisted = store.load(runId) ?: return
            if (persisted.finished) return
            persisted.items.filter { it.state != RecipeItemState.DONE && it.state != RecipeItemState.FAILED }.forEach { item ->
                store.markFailed(runId, item.documentId, failedStep = null, reasonKey = reasonKey)
                // A failed document is never resumed, so its working copy goes with it, as a failure during the run does.
                guarded { files.discard(files.workFile(runId, item.documentId)) }
            }
            finishRun(runId)
        }
    }

    /**
     * One run is continued by one caller at a time. The batch worker and a run started with its password both continue a run, and two of
     * them over the same working files would copy, step and publish the same document twice.
     */
    private val runLocks = HashMap<String, Mutex>()

    private suspend fun execute(runId: String, secret: String?, onItem: suspend (RecipeItem) -> Unit): RecipeRunSummary {
        val lock = synchronized(runLocks) { runLocks.getOrPut(runId) { Mutex() } }
        return lock.withLock { executeLocked(runId, secret, onItem) }
    }

    private suspend fun executeLocked(runId: String, secret: String?, onItem: suspend (RecipeItem) -> Unit): RecipeRunSummary {
        val persisted = store.load(runId) ?: return RecipeRunSummary(runId, emptyList(), finished = false)
        val recipe = when (val imported = PdfRecipeCodec.decode(persisted.recipeJson, registry)) {
            is RecipeImport.Imported -> {
                imported.recipe
            }

            is RecipeImport.Rejected -> {
                // The recipe was stored by this app, so this only happens when a step it used no longer exists. Each unfinished
                // document is failed with the reason, rather than the run silently doing nothing.
                persisted.items.filter { it.state != RecipeItemState.DONE && it.state != RecipeItemState.FAILED }.forEach { item ->
                    store.markFailed(runId, item.documentId, failedStep = null, reasonKey = REASON_RECIPE_UNREADABLE)
                }
                finishRun(runId)
                return summary(store.load(runId) ?: persisted)
            }
        }
        // The run is read once. Each document's record is kept here as the engine writes it, so a run of any size reads the store a fixed
        // number of times, rather than once per document.
        val records = persisted.items.toMutableList()
        for ((index, item) in persisted.items.withIndex()) {
            if (item.state == RecipeItemState.DONE || item.state == RecipeItemState.FAILED) continue
            val record = runItem(runId, recipe, item, secret)
            records[index] = record
            onItem(record)
        }
        finishRun(runId)
        return RecipeRunSummary(runId, records, finished = true)
    }

    /** Ends run [runId] in the store and gives back the copies it made of scans. */
    private suspend fun finishRun(runId: String) {
        store.finish(runId)
        sources?.release(runId)
    }

    /**
     * One document: the steps that work on its file, then the publish, then the steps that act on the published document. The steps
     * are in that order in the recipe: every step whose executor is [RecipeStepExecutor.afterPublish] comes after the publish, and the
     * rest come before it. Progress is written after each step and after the publish, so a resumed run continues from the step it was on
     * and does not publish the same file twice.
     */
    private suspend fun runItem(runId: String, recipe: PdfRecipe, item: RecipeItem, secret: String?): RecipeItem {
        val work = files.workFile(runId, item.documentId)
        store.markRunning(runId, item.documentId)
        val firstAfterPublish = recipe.steps.indexOfFirst { registry.executorOrNull(it.type)?.afterPublish == true }
            .let { if (it < 0) recipe.steps.size else it }
        // Read here, not when the run starts, so a resumed run reads the library as it is now.
        val naming = namingOf(item.documentId)
        var title = item.title
        var completed = item.completedSteps
        var publishedId = item.publishedId
        // The record as the store now holds it, built here from the engine's own writes, so the engine never reads the run back to learn it.
        fun recordOf(state: RecipeItemState, failedStep: String?, reasonKey: String?) = item.copy(
            state = state,
            title = title,
            completedSteps = completed,
            failedStep = failedStep,
            reasonKey = reasonKey,
            publishedId = publishedId,
        )
        suspend fun failed(failedStep: String?, reasonKey: String): RecipeItem {
            store.markFailed(runId, item.documentId, failedStep = failedStep, reasonKey = reasonKey)
            return recordOf(RecipeItemState.FAILED, failedStep, reasonKey)
        }
        if (publishedId == null && completed > 0 && !work.isFile) {
            // The publish removes the working file. A file gone after the steps means the publish ran and the process died before its
            // id was recorded: the document it made is the result, and it is not made a second time.
            publishedId = guarded { files.publishedIdIfMade(runId, item.documentId) }
            if (publishedId == null) return failed(null, REASON_WORK_FILE_MISSING)
            store.markPublished(runId, item.documentId, publishedId)
        }
        if (publishedId == null) {
            if (completed == 0 && !stageOrFail(item, work)) return failed(null, REASON_STAGE_FAILED)
            rewind(work, completed)
            for (index in completed until firstAfterPublish) {
                val step = recipe.steps[index]
                // A copy of the file as it was before the step, kept until the step is recorded: a step that edits the file in
                // place (page numbers, a watermark) and is cut off before its record would otherwise run again on its own
                // output at the resume, and stamp the pages twice.
                val before = beforeStep(work, index)
                guarded { work.copyTo(before, overwrite = true) }
                val outcome = runStep(step, StepContext(item.documentId, title, work, secret, naming.facts, naming.takenTitles))
                when {
                    outcome == null -> {
                        before.delete()
                        files.discard(work)
                        return failed(step.type, REASON_UNKNOWN_STEP)
                    }

                    outcome is StepOutcome.Succeeded -> {
                        title = outcome.title?.takeIf { it.isNotBlank() } ?: title
                        completed = index + 1
                        store.recordStep(runId, item.documentId, completed, title)
                        before.delete()
                    }

                    outcome is StepOutcome.Failed -> {
                        before.delete()
                        files.discard(work)
                        return failed(step.type, outcome.reasonKey)
                    }
                }
            }
            publishedId = guarded { files.publish(runId, item.documentId, title, work) }
            if (publishedId == null) {
                // A failed item is never resumed, so its working copy would stay on disk for good: it goes with the failure.
                guarded { files.discard(work) }
                return failed(null, REASON_PUBLISH_FAILED)
            }
            store.markPublished(runId, item.documentId, publishedId)
        }
        val target = publishedId ?: return failed(null, REASON_PUBLISH_FAILED)
        for (index in completed until recipe.steps.size) {
            val step = recipe.steps[index]
            val outcome = runStep(step, StepContext(target, title, work, secret, naming.facts, naming.takenTitles))
            when {
                outcome == null || outcome is StepOutcome.Failed -> {
                    // The document is published already: a failed send ends this record, not the document.
                    val reason = (outcome as? StepOutcome.Failed)?.reasonKey ?: REASON_UNKNOWN_STEP
                    return failed(step.type, reason)
                }

                outcome is StepOutcome.Succeeded -> {
                    completed = index + 1
                    store.recordStep(runId, item.documentId, completed, title)
                }
            }
        }
        store.markDone(runId, item.documentId)
        return recordOf(RecipeItemState.DONE, failedStep = null, reasonKey = null)
    }

    /** Where the work file is kept as it was before step [index], while that step runs. */
    private fun beforeStep(work: File, index: Int): File = File(work.parentFile, "${work.name}$BEFORE_STEP$index")

    /**
     * Puts the work file back as it was before step [completed], when a run was cut off inside that step: its copy from before
     * the step is still there, because the copy is removed only once the step is recorded. Copies for other steps are stale and
     * removed.
     */
    private fun rewind(work: File, completed: Int) {
        val prefix = "${work.name}$BEFORE_STEP"
        work.parentFile?.listFiles()?.filter { it.name.startsWith(prefix) }?.forEach { saved ->
            val restored = completed > 0 && saved.name == beforeStep(work, completed).name &&
                runCatching { Files.move(saved.toPath(), work.toPath(), StandardCopyOption.REPLACE_EXISTING) }.isSuccess
            if (!restored) saved.delete()
        }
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

    /** Copies the source of [item] into [work]. False when the copy fails; the caller records the failure. */
    private suspend fun stageOrFail(item: RecipeItem, work: File): Boolean = try {
        files.stage(item.sourcePath, work)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Exception) {
        false
    }

    /**
     * What the steps read from the library about the document: its naming facts and the titles of the other live documents. Both are
     * empty when the engine has no library, or the document is no longer live.
     */
    private suspend fun namingOf(documentId: String): DocumentNaming {
        val source = library ?: return DocumentNaming(facts = null, takenTitles = emptyList())
        val id = DocumentId(documentId)
        val facts = source.facts(id) ?: return DocumentNaming(facts = null, takenTitles = emptyList())
        return DocumentNaming(facts = RulePlanner.namingFacts(facts), takenTitles = source.titlesExcept(id))
    }

    private fun summary(persisted: PersistedRecipeRun): RecipeRunSummary =
        RecipeRunSummary(persisted.id, persisted.items, persisted.finished)

    /** A document's naming facts and the titles taken, as a Rename step reads them. */
    private class DocumentNaming(val facts: NamingFacts?, val takenTitles: List<String>)

    companion object {
        const val REASON_STEP_FAILED = "recipe_step_failed"
        const val REASON_UNKNOWN_STEP = "recipe_unknown_step"
        const val REASON_STAGE_FAILED = "recipe_source_unreadable"

        /** The suffix, before the step's index, of the copy of the work file kept while that step runs. */
        private const val BEFORE_STEP = ".before-"
        const val REASON_WORK_FILE_MISSING = "recipe_work_file_missing"
        const val REASON_PUBLISH_FAILED = "recipe_publish_failed"
        const val REASON_RECIPE_UNREADABLE = "recipe_unreadable"
    }
}
