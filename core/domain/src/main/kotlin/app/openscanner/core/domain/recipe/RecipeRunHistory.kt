// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import app.openscanner.core.database.RecipeDao
import app.openscanner.core.database.RecipeRunItemEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/** A run as the recipe list shows it: when it started, the name of its recipe, and whether every document has been handled. */
data class RecipeRunRow(
    val id: String,
    val recipeName: String,
    val createdAt: Long,
    val finished: Boolean,
)

/**
 * A run as the run screen shows it: its recipe's name, how many steps the recipe has, whether it has finished, and each document's
 * record in the order the run handles them.
 */
data class RecipeRunView(
    val id: String,
    val recipeName: String,
    val stepCount: Int,
    val finished: Boolean,
    val items: List<RecipeItem>,
) {
    val handled: Int get() = items.count { it.state == RecipeItemState.DONE || it.state == RecipeItemState.FAILED }
    val failed: Int get() = items.count { it.state == RecipeItemState.FAILED }
}

/**
 * The runs as they change (phase 5.5, FR-WFL-003): read from the run tables the engine writes, so the list and the run screen follow
 * a run in the background and after a restart without a second copy of its progress.
 */
class RecipeRunHistory(
    private val dao: RecipeDao,
    private val registry: RecipeStepRegistry,
) {
    /** Every run, newest first. */
    fun observeRuns(): Flow<List<RecipeRunRow>> = dao.observeRuns().map { runs ->
        runs.map { run ->
            RecipeRunRow(
                id = run.id,
                recipeName = nameOf(run.recipeJson),
                createdAt = run.createdAt,
                finished = run.finished,
            )
        }
    }

    /** One run as it changes, or null when there is no such run. */
    fun observeRun(runId: String): Flow<RecipeRunView?> = combine(dao.observeRun(runId), dao.observeItems(runId)) { run, items ->
        run?.let {
            val recipe = recipeOf(it.recipeJson)
            RecipeRunView(
                id = it.id,
                recipeName = recipe?.name ?: UNKNOWN_NAME,
                stepCount = recipe?.steps?.size ?: 0,
                finished = it.finished,
                items = items.map(::itemOf),
            )
        }
    }

    private fun nameOf(json: String): String = recipeOf(json)?.name ?: UNKNOWN_NAME

    /**
     * The recipes decoded so far, by their JSON. A run's recipe never changes, but the lists emit on every item's progress, and
     * decoding (and validating every step) each run's JSON on each emission was work repeated for nothing.
     */
    private val decoded = object : LinkedHashMap<String, Decoded>(DECODED_KEPT, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Decoded>?): Boolean = size > DECODED_KEPT
    }

    private fun recipeOf(json: String): PdfRecipe? {
        synchronized(decoded) { decoded[json] }?.let { return it.recipe }
        val recipe = (PdfRecipeCodec.decode(json, registry) as? RecipeImport.Imported)?.recipe
        synchronized(decoded) { decoded[json] = Decoded(recipe) }
        return recipe
    }

    /** A decoded recipe, or null for JSON that does not decode: kept either way, so a bad one is not decoded again. */
    private class Decoded(val recipe: PdfRecipe?)

    private fun itemOf(row: RecipeRunItemEntity): RecipeItem = RecipeItem(
        documentId = row.documentId,
        sourcePath = row.sourcePath,
        title = row.title,
        state = RecipeItemState.valueOf(row.state),
        completedSteps = row.completedSteps,
        failedStep = row.failedStep,
        reasonKey = row.reasonKey,
        publishedId = row.publishedId,
    )

    private companion object {
        const val UNKNOWN_NAME = ""

        /** How many recipes' decodings are kept: more than the run list shows. */
        const val DECODED_KEPT = 64
        const val LOAD_FACTOR = 0.75f
    }
}

/**
 * Starts a batch run from the screens (phase 5.5). The run is written to the database first, so either way it survives the screen
 * closing: [queue] hands it to the background worker, and [runWithSecret] runs it in the app's own scope for a run whose protect step
 * needs the password the person typed. That password is never stored, so a run that is continued later without it fails its protect
 * step with the reason saying so.
 */
interface RecipeRunHost {
    /** Records the run and its documents, without starting it. */
    suspend fun create(runId: String, recipe: PdfRecipe, documents: List<RecipeDocument>)

    /** Queues the run [runId] to continue in the background. */
    fun queue(runId: String)

    /** Runs [runId] to the end in the app's own scope, with [secret] for the steps that need it. */
    fun runWithSecret(runId: String, secret: String)
}
