// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Between the old shapes and [Automation] (Milestone R, R.7, decision D10).
 *
 * The schema migration converts every stored rule and recipe with these functions, Trash puts back a rule or a recipe deleted
 * before R.7 with them, and an imported recipe file of the old format is read with them. Each is pure, so the conversion of every
 * trigger, action and step kind is tested on the JVM against fixtures.
 *
 * The other direction serves the engines: [ruleActionOf] is the rule action a shared step plans as, and [recipeStepOf] is the recipe
 * step it runs as on a copy.
 */
object AutomationConversion {
    /** The automation a rule becomes: the same id, name, switch, conditions, options and times; each action a step. */
    fun fromRule(rule: Rule): Automation = Automation(
        id = AutomationId(rule.id.value),
        name = rule.name,
        enabled = rule.enabled,
        trigger = triggerOf(rule.trigger),
        conditions = rule.condition,
        steps = rule.actions.map(::stepOf),
        options = AutomationOptions(stopProcessing = rule.stopProcessing, holdWhenUnsure = rule.holdWhenUnsure),
        lastRunAt = rule.lastRunAt,
        createdAt = rule.createdAt,
        updatedAt = rule.updatedAt,
    )

    /** The automation a stored rule's JSON becomes, or null when the JSON is not a rule this build can read. */
    fun fromRuleJson(definition: String): Automation? = RuleCodec.decodeRule(definition)?.let(::fromRule)

    /**
     * The automation in [definition], which is either an automation's JSON or (in a Trash row written before R.7) a rule's. The two
     * are told apart by their lists: an automation always writes `steps`, a rule always writes `actions`. Reading a rule as an
     * automation would drop its actions, so the check comes first.
     */
    fun fromAutomationOrRuleJson(definition: String): Automation? {
        val root = runCatching { lenient.parseToJsonElement(definition) as? JsonObject }.getOrNull() ?: return null
        return when {
            root.containsKey("steps") -> AutomationCodec.decode(definition)
            root.containsKey("actions") -> fromRuleJson(definition)
            else -> null
        }
    }

    fun triggerOf(trigger: RuleTrigger): AutomationTrigger = when (trigger) {
        RuleTrigger.Finished -> AutomationTrigger.Finished
        is RuleTrigger.Captured -> AutomationTrigger.Scanned(trigger.mode)
        RuleTrigger.Imported -> AutomationTrigger.Imported
        is RuleTrigger.Scheduled -> AutomationTrigger.Scheduled(trigger.every)
    }

    /** The step a rule action is: every one of the seven is a shared step. */
    fun stepOf(action: RuleAction): AutomationStep = when (action) {
        is RuleAction.Rename -> AutomationStep.Rename(action.template)
        is RuleAction.MoveToFolder -> AutomationStep.MoveToFolder(action.folder)
        is RuleAction.AddTags -> AutomationStep.AddTags(action.tags)
        is RuleAction.RemoveTags -> AutomationStep.RemoveTags(action.tags)
        is RuleAction.SetColor -> AutomationStep.SetColor(action.color)
        is RuleAction.SetPinned -> AutomationStep.SetPinned(action.pinned)
        is RuleAction.SendTo -> AutomationStep.SendTo(action.destinationId)
    }

    /** The rule action a step plans as, or null for a step rules never had (a file step, the money steps). */
    fun ruleActionOf(step: AutomationStep): RuleAction? = when (step) {
        is AutomationStep.Rename -> RuleAction.Rename(step.template)
        is AutomationStep.MoveToFolder -> RuleAction.MoveToFolder(step.folder)
        is AutomationStep.AddTags -> RuleAction.AddTags(step.tags)
        is AutomationStep.RemoveTags -> RuleAction.RemoveTags(step.tags)
        is AutomationStep.SetColor -> RuleAction.SetColor(step.color)
        is AutomationStep.SetPinned -> RuleAction.SetPinned(step.pinned)
        is AutomationStep.SendTo -> RuleAction.SendTo(step.destinationId)
        is AutomationStep.FileStep, AutomationStep.ReadTotals, is AutomationStep.AddToExpenses -> null
    }

    /**
     * The automation a recipe file's text becomes: trigger "I tap Run", no conditions, each recipe step a step. Null when the text
     * is not a recipe (`schema` "openscanner.recipe"), has no name, or has no steps. Step settings are not checked here: the
     * importer checks them against the steps this build has, and a stored recipe was checked when it was saved.
     */
    fun fromRecipeJson(id: String, definition: String, createdAt: Long, updatedAt: Long): Automation? {
        val root = runCatching { lenient.parseToJsonElement(definition) as? JsonObject }.getOrNull() ?: return null
        if (root.text("schema") != RECIPE_SCHEMA) return null
        val name = root.text("name")?.trim().orEmpty()
        if (name.isEmpty()) return null
        val steps = (root["steps"] as? JsonArray).orEmpty().mapNotNull { element ->
            val step = element as? JsonObject ?: return@mapNotNull null
            val type = step.text("type") ?: return@mapNotNull null
            stepOfRecipe(type, (step["params"] as? JsonObject) ?: JsonObject(emptyMap()))
        }
        if (steps.isEmpty()) return null
        return Automation(
            id = AutomationId(id),
            name = name,
            trigger = AutomationTrigger.Manual,
            steps = steps,
            createdAt = createdAt,
            updatedAt = updatedAt,
        )
    }

    /**
     * The step a recipe step is. Rename and Send are the shared steps; the document steps a copy may take come back as themselves;
     * every other type (the PDF steps, and any a later build adds) is a [AutomationStep.FileStep] with its settings untouched.
     */
    fun stepOfRecipe(type: String, params: JsonObject): AutomationStep = when (type) {
        AutomationStepTypes.RENAME -> {
            AutomationStep.Rename(params.text("template").orEmpty())
        }

        AutomationStepTypes.SEND -> {
            AutomationStep.SendTo(params.text("destination").orEmpty())
        }

        AutomationStepTypes.MOVE -> {
            AutomationStep.MoveToFolder(params.text("folder")?.takeIf { it.isNotBlank() }?.let(::FolderId))
        }

        AutomationStepTypes.ADD_TAGS -> {
            AutomationStep.AddTags(params.textList("tags").map(::TagId))
        }

        AutomationStepTypes.REMOVE_TAGS -> {
            AutomationStep.RemoveTags(params.textList("tags").map(::TagId))
        }

        AutomationStepTypes.COLOUR -> {
            AutomationStep.SetColor(
                params.text("color")?.let { name -> DocumentColor.entries.firstOrNull { it.name == name } },
            )
        }

        AutomationStepTypes.PIN -> {
            AutomationStep.SetPinned((params["pinned"] as? JsonPrimitive)?.booleanOrNull ?: true)
        }

        AutomationStepTypes.READ_TOTALS -> {
            AutomationStep.ReadTotals
        }

        AutomationStepTypes.ADD_TO_EXPENSES -> {
            AutomationStep.AddToExpenses(params.text("category")?.takeIf { it.isNotBlank() }?.let(::ExpenseCategoryId))
        }

        else -> {
            AutomationStep.FileStep(type, params)
        }
    }

    /** The recipe step (type and settings) a step runs as on a copy: the inverse of [stepOfRecipe]. */
    fun recipeStepOf(step: AutomationStep): Pair<String, JsonObject> = when (step) {
        is AutomationStep.Rename -> AutomationStepTypes.RENAME to buildJsonObject { put("template", step.template) }

        is AutomationStep.SendTo -> AutomationStepTypes.SEND to buildJsonObject { put("destination", step.destinationId) }

        is AutomationStep.MoveToFolder -> AutomationStepTypes.MOVE to buildJsonObject {
            step.folder?.let { put("folder", it.value) }
        }

        is AutomationStep.AddTags -> AutomationStepTypes.ADD_TAGS to tagsParams(step.tags)

        is AutomationStep.RemoveTags -> AutomationStepTypes.REMOVE_TAGS to tagsParams(step.tags)

        is AutomationStep.SetColor -> AutomationStepTypes.COLOUR to buildJsonObject {
            step.color?.let { put("color", it.name) }
        }

        is AutomationStep.SetPinned -> AutomationStepTypes.PIN to buildJsonObject { put("pinned", step.pinned) }

        AutomationStep.ReadTotals -> AutomationStepTypes.READ_TOTALS to JsonObject(emptyMap())

        is AutomationStep.AddToExpenses -> AutomationStepTypes.ADD_TO_EXPENSES to buildJsonObject {
            step.categoryId?.let { put("category", it.value) }
        }

        is AutomationStep.FileStep -> step.type to step.params
    }

    /**
     * The steps in the order they run. An automation that changes the document runs its steps as written. One that makes a copy
     * runs the steps that make the copy first (the file steps, and Rename, which names the copy), then the steps that act on the
     * finished copy (file it, tag it, share it), because a copy can only be filed once it exists. The relative order inside each
     * part is kept. The editor saves steps in this order, so the sentence reads as it runs.
     */
    fun inRunOrder(steps: List<AutomationStep>): List<AutomationStep> {
        if (steps.none { it is AutomationStep.FileStep }) return steps
        val (making, after) = steps.partition { it is AutomationStep.FileStep || it is AutomationStep.Rename }
        return making + after
    }

    /** The recipe file format's schema name (phase 5.5). */
    const val RECIPE_SCHEMA: String = "openscanner.recipe"

    private val lenient = Json { ignoreUnknownKeys = true }

    private fun tagsParams(tags: List<TagId>): JsonObject = buildJsonObject {
        put("tags", buildJsonArray { tags.forEach { add(JsonPrimitive(it.value)) } })
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.textList(key: String): List<String> =
        (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
}
