// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.database.RecipeDao
import app.openscanner.core.data.rules.RuleStore
import app.openscanner.core.database.RecipeRunEntity
import app.openscanner.core.database.RecipeRunItemEntity
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationConversion
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** The run store on the app database (phase 5.5): every change a run makes is written here before the engine moves on. */
class RoomRecipeRunStore(
    private val dao: RecipeDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = System::currentTimeMillis,
) : RecipeRunStore {
    override suspend fun create(runId: String, recipeJson: String, items: List<RecipeItem>): Unit = withContext(dispatchers.io) {
        val stamp = now()
        // One transaction: a run recorded without its documents would be a run with nothing to resume.
        dao.insertRunWithItems(
            RecipeRunEntity(id = runId, recipeJson = recipeJson, finished = false, createdAt = stamp, updatedAt = stamp),
            items.mapIndexed { position, item ->
                RecipeRunItemEntity(
                    runId = runId,
                    documentId = item.documentId,
                    position = position,
                    sourcePath = item.sourcePath,
                    title = item.title,
                    state = item.state.name,
                    completedSteps = item.completedSteps,
                    failedStep = item.failedStep,
                    reasonKey = item.reasonKey,
                    publishedId = item.publishedId,
                )
            },
        )
    }

    override suspend fun load(runId: String): PersistedRecipeRun? = withContext(dispatchers.io) {
        val run = dao.run(runId) ?: return@withContext null
        PersistedRecipeRun(
            id = run.id,
            recipeJson = run.recipeJson,
            finished = run.finished,
            items = dao.items(runId).map { row ->
                RecipeItem(
                    documentId = row.documentId,
                    sourcePath = row.sourcePath,
                    title = row.title,
                    state = RecipeItemState.valueOf(row.state),
                    completedSteps = row.completedSteps,
                    failedStep = row.failedStep,
                    reasonKey = row.reasonKey,
                    publishedId = row.publishedId,
                )
            },
        )
    }

    override suspend fun markRunning(runId: String, documentId: String): Unit = withContext(dispatchers.io) {
        dao.setItemState(runId, documentId, RecipeItemState.RUNNING.name, failedStep = null, reasonKey = null)
    }

    override suspend fun recordStep(runId: String, documentId: String, completedSteps: Int, title: String): Unit =
        withContext(dispatchers.io) { dao.setItemProgress(runId, documentId, completedSteps, title) }

    override suspend fun markPublished(runId: String, documentId: String, publishedId: String): Unit = withContext(dispatchers.io) {
        dao.setItemPublished(runId, documentId, publishedId)
    }

    override suspend fun markDone(runId: String, documentId: String): Unit = withContext(dispatchers.io) {
        dao.setItemState(runId, documentId, RecipeItemState.DONE.name, failedStep = null, reasonKey = null)
    }

    override suspend fun markFailed(runId: String, documentId: String, failedStep: String?, reasonKey: String): Unit =
        withContext(dispatchers.io) {
            dao.setItemState(runId, documentId, RecipeItemState.FAILED.name, failedStep = failedStep, reasonKey = reasonKey)
        }

    override suspend fun finish(runId: String): Unit = withContext(dispatchers.io) {
        dao.setRunFinished(runId, finished = true, now = now())
    }
}

/**
 * The automations as a run on chosen documents and the file import and export read them (Milestone R, R.7, decision D10).
 *
 * It keeps the name it had when recipes were a table of their own. Since R.7 a recipe is an automation with the trigger "I tap
 * Run", stored with the others in the [RuleStore], and this turns one with a file step into the [PdfRecipe] the recipe engine runs
 * on each document's copy. Export writes the automation file (the new shape, with its format version); import reads that file
 * and the recipe files made before R.7.
 */
class RecipeLibrary(
    private val store: RuleStore,
    private val registry: RecipeStepRegistry,
) {
    suspend fun automation(id: String): Automation? = store.automation(AutomationId(id))

    /** The recipe automation [id] runs on a copy, or null when there is no such automation or it changes documents in place. */
    suspend fun get(id: String): PdfRecipe? = automation(id)?.takeIf { it.makesCopies }?.let(::recipeOf)

    /** The automation file of [id], or null when there is no such automation. */
    suspend fun export(id: String): String? = automation(id)?.let { AutomationFileCodec.encode(it) }

    /** Checks a file's text as an automation file or a recipe file. Nothing is stored; [add] stores what an accepted import gives. */
    fun check(text: String): AutomationImport = AutomationFileCodec.decode(text, registry)

    /** Stores an imported automation at the end of the list. */
    suspend fun add(automation: Automation) {
        store.save(automation)
    }

    companion object {
        /**
         * The recipe [automation] runs on each copy: its steps in run order, each as the recipe step it is. The name is cut to what a
         * recipe may carry, because the engine stores the run's recipe through the recipe codec.
         */
        fun recipeOf(automation: Automation): PdfRecipe = PdfRecipe(
            name = automation.name.trim().take(PdfRecipeCodec.MAX_NAME_LENGTH).ifEmpty { automation.id.value },
            steps = AutomationConversion.inRunOrder(automation.steps).map { step ->
                val (type, params) = AutomationConversion.recipeStepOf(step)
                RecipeStep(type, params)
            },
        )
    }
}

/**
 * The working files of a run and the results it publishes (phase 5.5). A working copy lives in [workRoot] under the run's id, so a
 * resumed run finds the copy it was changing. A finished document is published as a new PDF document, and the original is untouched.
 */
class RecipeFilesOnDisk(
    private val repository: DocumentRepository,
    private val editor: PdfEditor,
    private val workRoot: File,
) : RecipeFiles {
    override fun workFile(runId: String, documentId: String): File = File(File(workRoot, runId), "$documentId.pdf")

    /** The copy of a whole PDF is file I/O, so it runs on the IO dispatcher whatever the run was started on. */
    override suspend fun stage(sourcePath: String, workFile: File): Boolean = withContext(Dispatchers.IO) {
        workFile.parentFile?.mkdirs()
        try {
            Files.copy(File(sourcePath).toPath(), workFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (failure: java.io.IOException) {
            false
        }
    }

    override suspend fun publish(runId: String, documentId: String, title: String, workFile: File): String? {
        val id = publishedIdOf(runId, documentId)
        // A publish that already made the document is done: the working file was removed by it, so there is nothing to make again.
        if (repository.document(DocumentId(id)) != null) return id
        val pages = when (val opened = editor.inspect(workFile.absolutePath, null)) {
            is PdfOpenResult.Opened -> opened.info.pageCount
            else -> return null
        }
        return repository.createToolDocument(title, workFile, pages, id = DocumentId(id)).getOrNull()?.id?.value
    }

    override suspend fun publishedIdIfMade(runId: String, documentId: String): String? {
        val id = publishedIdOf(runId, documentId)
        return id.takeIf { repository.document(DocumentId(it)) != null }
    }

    /** The id a run's publish of a document takes: the same on every attempt, and the same for the same run and document only. */
    private fun publishedIdOf(runId: String, documentId: String): String =
        "d" + UUID.nameUUIDFromBytes("recipe-publish:$runId:$documentId".toByteArray()).toString().replace("-", "").uppercase()

    override suspend fun discard(workFile: File) {
        workFile.delete()
    }
}
