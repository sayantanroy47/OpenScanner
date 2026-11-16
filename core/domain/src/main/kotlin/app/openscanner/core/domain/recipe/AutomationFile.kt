// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationCodec
import app.openscanner.core.model.AutomationConversion
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationTrigger
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The outcome of reading an automation file: an automation that passed every check, or every problem found in the file. */
sealed interface AutomationImport {
    data class Imported(val automation: Automation) : AutomationImport

    data class Rejected(val problems: List<RecipeProblem>) : AutomationImport
}

/**
 * The automation file (Milestone R, R.7, decision D10): what Share as a file writes and Import reads.
 *
 * An export is the new shape: `{"schema": "openscanner.automation", "formatVersion": 1, "automation": {...}}`, the automation as
 * the app stores it, so its trigger, conditions and every step travel. An import reads that shape and the recipe files of phase
 * 5.5 (`"schema": "openscanner.recipe"`), which become "When I tap Run" automations. Either way the steps are checked against
 * the steps this build has, every problem is reported rather than the first, and a newer format version is refused, never guessed
 * at. An imported automation gets a new id, so importing the same file twice gives two automations, as importing a recipe did.
 *
 * Older builds read only recipe files, so an exported automation does not open in a build before R.7; the recipe format is still
 * read here, so files made before R.7 keep importing.
 */
object AutomationFileCodec {
    const val SCHEMA: String = "openscanner.automation"

    fun encode(automation: Automation): String {
        val stored = pretty.parseToJsonElement(AutomationCodec.encode(automation))
        val document = buildJsonObject {
            put("schema", SCHEMA)
            put("formatVersion", AutomationCodec.FORMAT_VERSION)
            put("automation", stored)
        }
        return pretty.encodeToString(JsonObject.serializer(), document)
    }

    /** Reads [text] as an automation file or a recipe file. [newId] names the imported automation; [now] stamps it. */
    fun decode(
        text: String,
        registry: RecipeStepRegistry,
        newId: () -> AutomationId = { AutomationId.next() },
        now: () -> Long = System::currentTimeMillis,
    ): AutomationImport {
        val root = runCatching { pretty.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return AutomationImport.Rejected(listOf(RecipeProblem.NotJson))
        return when (val schema = root["schema"]?.stringOrNull()) {
            PdfRecipeCodec.SCHEMA -> fromRecipeFile(text, registry, newId(), now())
            SCHEMA -> fromAutomationFile(root, registry, newId(), now())
            else -> AutomationImport.Rejected(listOf(RecipeProblem.WrongSchema(schema)))
        }
    }

    /** The problems [automation] has as a file, or none: the same checks an import makes, so the editor can say what to fix. */
    fun problemsOf(automation: Automation, registry: RecipeStepRegistry): List<RecipeProblem> {
        val problems = mutableListOf<RecipeProblem>()
        val name = automation.name.trim()
        when {
            name.isEmpty() -> problems += RecipeProblem.NoName
            name.length > PdfRecipeCodec.MAX_NAME_LENGTH -> problems += RecipeProblem.NameTooLong(name.length)
        }
        when {
            automation.steps.isEmpty() -> problems += RecipeProblem.NoSteps
            automation.steps.size > PdfRecipeCodec.MAX_STEPS -> problems += RecipeProblem.TooManySteps(automation.steps.size)
        }
        automation.steps.forEachIndexed { index, step ->
            if (step !is AutomationStep.FileStep) return@forEachIndexed
            val executor = registry.executorOrNull(step.type)
            if (executor == null) {
                problems += RecipeProblem.UnknownStep(index, step.type)
            } else {
                executor.validate(step.params)?.let { problems += RecipeProblem.BadStepParams(index, step.type, it) }
            }
        }
        return problems
    }

    private fun fromRecipeFile(text: String, registry: RecipeStepRegistry, id: AutomationId, now: Long): AutomationImport =
        when (val read = PdfRecipeCodec.decode(text, registry)) {
            is RecipeImport.Rejected -> AutomationImport.Rejected(read.problems)

            is RecipeImport.Imported -> AutomationImport.Imported(
                Automation(
                    id = id,
                    name = read.recipe.name,
                    trigger = AutomationTrigger.Manual,
                    steps = AutomationConversion.inRunOrder(
                        read.recipe.steps.map { AutomationConversion.stepOfRecipe(it.type, it.params) },
                    ),
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }

    private fun fromAutomationFile(root: JsonObject, registry: RecipeStepRegistry, id: AutomationId, now: Long): AutomationImport {
        val version = (root["formatVersion"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
        if (version == null || version < 1 || version > AutomationCodec.FORMAT_VERSION) {
            return AutomationImport.Rejected(listOf(RecipeProblem.UnsupportedVersion(version ?: 0)))
        }
        val body = root["automation"] as? JsonObject ?: return AutomationImport.Rejected(listOf(RecipeProblem.NotJson))
        val read = AutomationCodec.decode(body.toString())
            ?: return AutomationImport.Rejected(listOf(RecipeProblem.NotJson))
        // "Another app asks" has no stored steps: its settings are this phone's, so it is not something a file can carry.
        if (read.trigger is AutomationTrigger.OtherApp) return AutomationImport.Rejected(listOf(RecipeProblem.NoSteps))
        // An imported automation arrives switched off. A file from someone else could otherwise act on every new document
        // (send, move, rename) without the person ever having looked at it; they switch it on once they have.
        val automation = read.copy(
            id = id,
            name = read.name.trim(),
            enabled = false,
            steps = AutomationConversion.inRunOrder(read.steps),
            lastRunAt = null,
            createdAt = now,
            updatedAt = now,
        )
        val problems = problemsOf(automation, registry)
        return if (problems.isEmpty()) AutomationImport.Imported(automation) else AutomationImport.Rejected(problems)
    }

    private val pretty = kotlinx.serialization.json.Json {
        prettyPrint = true
        encodeDefaults = true
    }

    private fun JsonElement.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
}
