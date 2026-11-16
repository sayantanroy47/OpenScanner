// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put

/**
 * A saved PDF tool chain (FR-WFL-003, phase 5.5): an ordered list of steps that run one after another on each document.
 *
 * A step is data: its [type] names the executor that runs it and [params] are that executor's settings. Keeping steps as data is
 * what lets a recipe be stored, exported as JSON and imported, and lets a later tool add a step type without changing this model.
 * A recipe holds no secrets: a step that needs a password (protect) asks for it when the recipe runs, so it is not offered here.
 */
data class PdfRecipe(
    val name: String,
    val steps: List<RecipeStep>,
)

/** One step of a [PdfRecipe]: the executor's [type] and its settings in [params]. */
data class RecipeStep(
    val type: String,
    val params: JsonObject = JsonObject(emptyMap()),
)

/** The outcome of [PdfRecipeCodec.decode]: a recipe that passed every check, or every problem found in the file. */
sealed interface RecipeImport {
    data class Imported(val recipe: PdfRecipe) : RecipeImport

    data class Rejected(val problems: List<RecipeProblem>) : RecipeImport
}

/** A reason a recipe file or recipe cannot be used. Each one names what is wrong so a person can fix the file. */
sealed interface RecipeProblem {
    data object NotJson : RecipeProblem

    /** The file is not a recipe file: its `schema` is missing or is not [PdfRecipeCodec.SCHEMA]. */
    data class WrongSchema(val found: String?) : RecipeProblem

    /** The file was written by a newer version of the app, whose steps this version does not know. */
    data class UnsupportedVersion(val found: Int) : RecipeProblem

    data object NoName : RecipeProblem

    data class NameTooLong(val length: Int) : RecipeProblem

    data object NoSteps : RecipeProblem

    data class TooManySteps(val count: Int) : RecipeProblem

    data class UnknownStep(val index: Int, val type: String) : RecipeProblem

    data class BadStepParams(val index: Int, val type: String, val reason: String) : RecipeProblem
}

/**
 * The JSON form of a recipe (FR-WFL-003: JSON import and export).
 *
 * The file is `{"schema": "openscanner.recipe", "schemaVersion": 1, "name": ..., "steps": [{"type": ..., "params": {...}}]}`.
 * [decode] checks the schema, the version, the name, the number of steps, each step type against the registry and each step's
 * parameters against its executor, and reports every problem it finds rather than the first. A file with a newer [SCHEMA_VERSION]
 * is refused, never guessed at.
 */
object PdfRecipeCodec {
    const val SCHEMA: String = "openscanner.recipe"
    const val SCHEMA_VERSION: Int = 1
    const val MAX_STEPS: Int = 20
    const val MAX_NAME_LENGTH: Int = 80

    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    fun encode(recipe: PdfRecipe): String {
        val document = buildJsonObject {
            put("schema", SCHEMA)
            put("schemaVersion", SCHEMA_VERSION)
            put("name", recipe.name)
            put(
                "steps",
                buildJsonArray {
                    recipe.steps.forEach { step ->
                        add(
                            buildJsonObject {
                                put("type", step.type)
                                put("params", step.params)
                            },
                        )
                    }
                },
            )
        }
        return json.encodeToString(JsonObject.serializer(), document)
    }

    fun decode(text: String, registry: RecipeStepRegistry): RecipeImport {
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return RecipeImport.Rejected(listOf(RecipeProblem.NotJson))
        val problems = mutableListOf<RecipeProblem>()

        val schema = root["schema"]?.stringOrNull()
        if (schema != SCHEMA) problems += RecipeProblem.WrongSchema(schema)
        val version = root["schemaVersion"]?.intOrNull()
        if (version == null || version > SCHEMA_VERSION || version < 1) {
            problems += RecipeProblem.UnsupportedVersion(version ?: 0)
        }

        val name = root["name"]?.stringOrNull()?.trim().orEmpty()
        when {
            name.isEmpty() -> problems += RecipeProblem.NoName
            name.length > MAX_NAME_LENGTH -> problems += RecipeProblem.NameTooLong(name.length)
        }

        val stepElements = root["steps"]?.let { runCatching { it.jsonArray }.getOrNull() }.orEmpty()
        val steps = mutableListOf<RecipeStep>()
        when {
            stepElements.isEmpty() -> problems += RecipeProblem.NoSteps
            stepElements.size > MAX_STEPS -> problems += RecipeProblem.TooManySteps(stepElements.size)
        }
        stepElements.forEachIndexed { index, element ->
            val step = element as? JsonObject
            val type = step?.get("type")?.stringOrNull()
            val params = (step?.get("params") as? JsonObject) ?: JsonObject(emptyMap())
            val executor = type?.let { registry.executorOrNull(it) }
            when {
                type == null || executor == null -> {
                    problems += RecipeProblem.UnknownStep(index, type.orEmpty())
                }

                else -> {
                    val reason = executor.validate(params)
                    if (reason != null) {
                        problems += RecipeProblem.BadStepParams(index, type, reason)
                    } else {
                        steps += RecipeStep(type, params)
                    }
                }
            }
        }

        return if (problems.isEmpty()) {
            RecipeImport.Imported(PdfRecipe(name = name, steps = steps))
        } else {
            RecipeImport.Rejected(problems)
        }
    }

    private fun JsonElement.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonElement.intOrNull(): Int? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
}
