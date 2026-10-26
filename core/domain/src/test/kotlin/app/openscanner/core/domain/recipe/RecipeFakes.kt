// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import kotlinx.serialization.json.JsonObject
import java.io.File

/** A run store in memory, with every write the engine makes recorded where a test can read it. */
class MemoryRunStore : RecipeRunStore {
    class Run(var recipeJson: String, var finished: Boolean, val items: MutableList<RecipeItem>)

    val runs: MutableMap<String, Run> = linkedMapOf()

    override suspend fun create(runId: String, recipeJson: String, items: List<RecipeItem>) {
        runs[runId] = Run(recipeJson, finished = false, items = items.toMutableList())
    }

    override suspend fun load(runId: String): PersistedRecipeRun? = runs[runId]?.let {
        PersistedRecipeRun(id = runId, recipeJson = it.recipeJson, finished = it.finished, items = it.items.toList())
    }

    override suspend fun markRunning(runId: String, documentId: String) = update(runId, documentId) {
        it.copy(state = RecipeItemState.RUNNING)
    }

    override suspend fun recordStep(runId: String, documentId: String, completedSteps: Int, title: String) = update(runId, documentId) {
        it.copy(completedSteps = completedSteps, title = title)
    }

    override suspend fun markPublished(runId: String, documentId: String, publishedId: String) = update(runId, documentId) {
        it.copy(publishedId = publishedId)
    }

    override suspend fun markDone(runId: String, documentId: String) = update(runId, documentId) {
        it.copy(state = RecipeItemState.DONE, failedStep = null, reasonKey = null)
    }

    override suspend fun markFailed(runId: String, documentId: String, failedStep: String?, reasonKey: String) = update(runId, documentId) {
        it.copy(state = RecipeItemState.FAILED, failedStep = failedStep, reasonKey = reasonKey)
    }

    override suspend fun finish(runId: String) {
        runs.getValue(runId).finished = true
    }

    private fun update(runId: String, documentId: String, change: (RecipeItem) -> RecipeItem) {
        val run = runs.getValue(runId)
        val index = run.items.indexOfFirst { it.documentId == documentId }
        check(index >= 0) { "no document $documentId in run $runId" }
        run.items[index] = change(run.items[index])
    }
}

/** Working files and publishing on a real temporary directory, so the engine's file checks mean what they mean on a device. */
class DiskRecipeFiles(private val root: File) : RecipeFiles {
    /** Each publish, in order: the document id and the title it was published under. */
    val published: MutableList<Pair<String, String>> = mutableListOf()

    /** Documents whose publish fails. */
    var failPublishFor: Set<String> = emptySet()

    override fun workFile(runId: String, documentId: String): File = File(File(root, runId), "$documentId.pdf")

    override suspend fun stage(sourcePath: String, workFile: File): Boolean {
        workFile.parentFile?.mkdirs()
        File(sourcePath).copyTo(workFile, overwrite = true)
        return true
    }

    /** The documents a publish has made, so a repeated publish of one makes nothing new, as the real one does. */
    private val made: MutableSet<String> = mutableSetOf()

    override suspend fun publish(runId: String, documentId: String, title: String, workFile: File): String? {
        if (documentId in failPublishFor) return null
        if (made.add(documentId)) published += documentId to title
        workFile.delete()
        return "published-$documentId"
    }

    override suspend fun publishedIdIfMade(runId: String, documentId: String): String? =
        "published-$documentId".takeIf { documentId in made }

    override suspend fun discard(workFile: File) {
        workFile.delete()
    }
}

/** A thrown [Error] stands in for the process being killed: the engine must not catch it, so the run stops where it is. */
class ProcessKilled : Error("process killed")

/** A step executor whose behaviour a test scripts. [log] records each run as `document:step`, in the order they happen. */
class ScriptedStep(
    override val type: String,
    private val log: MutableList<String>,
    private val validation: String? = null,
    private val behaviour: suspend (StepContext) -> StepOutcome = { StepOutcome.Succeeded() },
) : RecipeStepExecutor {
    override fun validate(params: JsonObject): String? = validation

    override suspend fun run(context: StepContext, params: JsonObject): StepOutcome {
        log += "${context.documentId}:$type"
        check(context.workFile.isFile) { "the working file of ${context.documentId} is missing" }
        return behaviour(context)
    }
}

/** Source files on disk for [count] documents, named `doc0.pdf` … and their [RecipeDocument]s. */
fun sourceDocuments(directory: File, count: Int): List<RecipeDocument> = (0 until count).map { index ->
    val source = File(directory, "doc$index.pdf")
    source.writeText("bytes of document $index")
    RecipeDocument(documentId = "doc$index", sourcePath = source.absolutePath, title = "Document $index")
}
