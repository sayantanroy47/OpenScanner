// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import kotlinx.serialization.json.JsonObject
import java.io.File

/**
 * One step type of a recipe (phase 5.5, FR-WFL-003). The extension point for recipes: a tool adds a step by contributing one
 * executor, and the engine, the codec and the editor find it through [RecipeStepRegistry]. Nothing else changes.
 *
 * An executor works on the document's working file in place. It writes its result to a temporary file and renames it over the
 * working file, so a failure or a killed process leaves the working file as the step found it.
 */
interface RecipeStepExecutor {
    /** The name a recipe file uses for this step (`"type"`). Unique across the registry. */
    val type: String

    /** Null when [params] are usable; otherwise the reason they are not, in words a person can act on. */
    fun validate(params: JsonObject): String?

    /**
     * True for a step that acts on the published document (send it somewhere) rather than on the working file. Such steps run after
     * the document has been published, in the order they appear in the recipe, and are given the new document's id.
     */
    val afterPublish: Boolean get() = false

    /** Runs the step on the working file of the document in [context], with [params] already validated. */
    suspend fun run(context: StepContext, params: JsonObject): StepOutcome
}

/**
 * What a step is given: the document it runs for, its title so far, and the working file it changes.
 *
 * [secret] is the password the person typed when the batch started, when the run has one. It is held in memory for that run only:
 * it is never stored, so a run resumed by a new process has none and a step that needs it fails with its reason instead.
 */
data class StepContext(
    val documentId: String,
    val title: String,
    val workFile: File,
    val secret: String? = null,
)

/** The outcome of one step. A [Succeeded] step may rename the document; a [Failed] one names why, as a reason key. */
sealed interface StepOutcome {
    data class Succeeded(val title: String? = null) : StepOutcome

    data class Failed(val reasonKey: String) : StepOutcome
}

/**
 * Every step executor the app has, by type. Built once from the contributed executors; a duplicate type is a programming error and
 * fails at construction rather than silently replacing one step with another.
 */
class RecipeStepRegistry(executors: Collection<RecipeStepExecutor>) {
    private val byType: Map<String, RecipeStepExecutor> = executors.associateBy { it.type }

    init {
        require(byType.size == executors.size) { "two recipe steps share a type" }
    }

    fun executorOrNull(type: String): RecipeStepExecutor? = byType[type]

    val types: Set<String> get() = byType.keys
}
