// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.database.RecipeDao
import app.openscanner.core.database.RecipeEntity
import app.openscanner.core.database.RecipeRunEntity
import app.openscanner.core.database.RecipeRunItemEntity
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfOpenResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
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
        dao.insertRun(RecipeRunEntity(id = runId, recipeJson = recipeJson, finished = false, createdAt = stamp, updatedAt = stamp))
        dao.insertItems(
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

/** A saved recipe as the list shows it. */
data class SavedRecipe(val id: String, val name: String)

/**
 * The saved recipes (FR-WFL-003): the list, the editor's save, delete, and the JSON export and import. A recipe is checked by the
 * codec before it is stored, so a stored recipe always decodes; an import is checked the same way and nothing is stored when it fails.
 */
class RecipeLibrary(
    private val dao: RecipeDao,
    private val registry: RecipeStepRegistry,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = System::currentTimeMillis,
) {
    fun observe(): Flow<List<SavedRecipe>> = dao.observeRecipes().map { rows -> rows.map { SavedRecipe(it.id, it.name) } }

    suspend fun get(id: String): PdfRecipe? = withContext(dispatchers.io) {
        val row = dao.recipe(id) ?: return@withContext null
        (PdfRecipeCodec.decode(row.definition, registry) as? RecipeImport.Imported)?.recipe
    }

    /**
     * Stores [recipe] under [id], or under a new id when [id] is null. Returns the id, or null when the recipe fails the codec's checks
     * (its problems are what [PdfRecipeCodec.decode] reports for the encoded form).
     */
    suspend fun save(id: String?, recipe: PdfRecipe): String? = withContext(dispatchers.io) {
        val encoded = PdfRecipeCodec.encode(recipe)
        if (PdfRecipeCodec.decode(encoded, registry) !is RecipeImport.Imported) return@withContext null
        val stamp = now()
        val existing = id?.let { dao.recipe(it) }
        val target = existing?.id ?: UUID.randomUUID().toString()
        dao.upsertRecipe(
            RecipeEntity(
                id = target,
                name = recipe.name,
                definition = encoded,
                createdAt = existing?.createdAt ?: stamp,
                updatedAt = stamp,
            ),
        )
        target
    }

    suspend fun delete(id: String): Unit = withContext(dispatchers.io) { dao.deleteRecipe(id) }

    /** The recipe's JSON file text, or null when there is no such recipe. */
    suspend fun export(id: String): String? = withContext(dispatchers.io) {
        dao.recipe(id)?.definition
    }

    /** Checks a file's text as a recipe. Nothing is stored; the caller saves the recipe it gets back when the import is accepted. */
    fun check(text: String): RecipeImport = PdfRecipeCodec.decode(text, registry)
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

    override suspend fun stage(sourcePath: String, workFile: File): Boolean {
        workFile.parentFile?.mkdirs()
        return try {
            Files.copy(File(sourcePath).toPath(), workFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (failure: java.io.IOException) {
            false
        }
    }

    override suspend fun publish(documentId: String, title: String, workFile: File): String? {
        val pages = when (val opened = editor.inspect(workFile.absolutePath, null)) {
            is PdfOpenResult.Opened -> opened.info.pageCount
            else -> return null
        }
        return repository.createToolDocument(title, workFile, pages).getOrNull()?.id?.value
    }

    override suspend fun discard(workFile: File) {
        workFile.delete()
    }
}
