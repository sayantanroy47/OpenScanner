// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

/**
 * Every rule and every recipe converts into one automation and loses nothing (Milestone R, R.7, D10): each trigger, each condition,
 * each of the seven actions and each recipe step, on fixtures written the way the old stores wrote them. The stored shape
 * round-trips exactly, and the recipe steps a copy runs come back as the steps they were.
 */
class AutomationConversionTest {
    private val folder = FolderId("f-expenses")
    private val tag = TagId("t-tax")

    private val everyCondition = RuleCondition.Group(
        all = false,
        items = listOf(
            RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, 0.9f),
            RuleCondition.TextContains(TextSubject.ISSUER, TextMatcher.REGEX, "cro+ma"),
            RuleCondition.FieldIs("DATE", CompareOp.AFTER, "2026-01-01", 0.5f),
            RuleCondition.HasTag(tag, present = false),
            RuleCondition.InFolder(folder),
            RuleCondition.PageCount(CompareOp.AT_LEAST, 2),
            RuleCondition.SourceModeIs(SourceMode.RECEIPT),
            RuleCondition.Group(all = true),
        ),
    )

    private val everyAction = listOf(
        RuleAction.Rename("Receipt {issuer} {date:yyyy-MM-dd}"),
        RuleAction.MoveToFolder(folder),
        RuleAction.MoveToFolder(null),
        RuleAction.AddTags(listOf(tag)),
        RuleAction.RemoveTags(listOf(tag)),
        RuleAction.SetColor(DocumentColor.SAGE),
        RuleAction.SetColor(null),
        RuleAction.SetPinned(true),
        RuleAction.SendTo("profile:3"),
    )

    private fun rule(trigger: RuleTrigger) = Rule(
        id = RuleId("r-1"),
        name = "Receipts",
        enabled = false,
        trigger = trigger,
        condition = everyCondition,
        actions = everyAction,
        stopProcessing = true,
        holdWhenUnsure = false,
        lastRunAt = 40L,
        createdAt = 10L,
        updatedAt = 20L,
    )

    @Test
    fun `every rule trigger becomes its automation trigger`() {
        val pairs = listOf(
            RuleTrigger.Finished to AutomationTrigger.Finished,
            RuleTrigger.Captured(null) to AutomationTrigger.Scanned(null),
            RuleTrigger.Captured(SourceMode.RECEIPT) to AutomationTrigger.Scanned(SourceMode.RECEIPT),
            RuleTrigger.Imported to AutomationTrigger.Imported,
            RuleTrigger.Scheduled(Cadence.DAILY) to AutomationTrigger.Scheduled(Cadence.DAILY),
            RuleTrigger.Scheduled(Cadence.MONTHLY) to AutomationTrigger.Scheduled(Cadence.MONTHLY),
        )
        pairs.forEach { (old, new) -> assertThat(AutomationConversion.fromRule(rule(old)).trigger).isEqualTo(new) }
    }

    @Test
    fun `a stored rule converts whole, keeping its id, conditions, options and times`() {
        val stored = RuleCodec.encodeRule(rule(RuleTrigger.Captured(SourceMode.RECEIPT)))

        val automation = AutomationConversion.fromRuleJson(stored)!!

        assertThat(automation.id).isEqualTo(AutomationId("r-1"))
        assertThat(automation.name).isEqualTo("Receipts")
        assertThat(automation.enabled).isFalse()
        assertThat(automation.conditions).isEqualTo(everyCondition)
        assertThat(automation.options).isEqualTo(AutomationOptions(stopProcessing = true, holdWhenUnsure = false))
        assertThat(automation.lastRunAt).isEqualTo(40L)
        assertThat(automation.createdAt).isEqualTo(10L)
        assertThat(automation.updatedAt).isEqualTo(20L)
        assertThat(automation.makesCopies).isFalse()
        assertThat(automation.runsByItself).isTrue()
    }

    @Test
    fun `each of the seven actions is a shared step, and plans back as the same action`() {
        val steps = everyAction.map(AutomationConversion::stepOf)

        assertThat(steps).containsExactly(
            AutomationStep.Rename("Receipt {issuer} {date:yyyy-MM-dd}"),
            AutomationStep.MoveToFolder(folder),
            AutomationStep.MoveToFolder(null),
            AutomationStep.AddTags(listOf(tag)),
            AutomationStep.RemoveTags(listOf(tag)),
            AutomationStep.SetColor(DocumentColor.SAGE),
            AutomationStep.SetColor(null),
            AutomationStep.SetPinned(true),
            AutomationStep.SendTo("profile:3"),
        ).inOrder()
        assertThat(steps.map(AutomationConversion::ruleActionOf)).isEqualTo(everyAction)
        assertThat(AutomationConversion.ruleActionOf(AutomationStep.ReadTotals)).isNull()
    }

    @Test
    fun `a rule this build cannot read converts to nothing`() {
        assertThat(AutomationConversion.fromRuleJson("{nope")).isNull()
        assertThat(AutomationConversion.fromRuleJson("""{"id":"x","name":"n","trigger":{"kind":"fromTheFuture"}}""")).isNull()
    }

    /** A recipe file as phase 5.5 stored it, with every step the recipe engine has. */
    private val recipeFile = """
        {"schema":"openscanner.recipe","schemaVersion":1,"name":"Office",
         "steps":[
           {"type":"compress","params":{"maxDpi":150,"jpegQuality":70,"colorMode":"grayscale"}},
           {"type":"make-searchable","params":{"mode":"skipText"}},
           {"type":"page-numbers","params":{"position":"bottom-center","startAt":1}},
           {"type":"watermark","params":{"text":"COPY","strength":"light"}},
           {"type":"protect","params":{"print":true,"copy":false}},
           {"type":"rename","params":{"template":"{title} small"}},
           {"type":"send","params":{"destination":"drive"}},
           {"type":"from-a-newer-build","params":{"x":1}}
         ]}
    """.trimIndent()

    @Test
    fun `a stored recipe becomes I tap Run with every step, settings untouched`() {
        val automation = AutomationConversion.fromRecipeJson("rec-1", recipeFile, createdAt = 5L, updatedAt = 6L)!!

        assertThat(automation.id).isEqualTo(AutomationId("rec-1"))
        assertThat(automation.name).isEqualTo("Office")
        assertThat(automation.trigger).isEqualTo(AutomationTrigger.Manual)
        assertThat(automation.conditions).isEqualTo(RuleCondition.Group(all = true))
        assertThat(automation.makesCopies).isTrue()
        assertThat(automation.createdAt).isEqualTo(5L)
        val steps = automation.steps
        assertThat(steps).hasSize(8)
        assertThat((steps[0] as AutomationStep.FileStep).type).isEqualTo("compress")
        assertThat((steps[0] as AutomationStep.FileStep).params["maxDpi"]).isEqualTo(JsonPrimitive(150))
        assertThat(steps.take(5).map { StepKind.of(it) }).containsExactly(
            StepKind.MAKE_SMALLER,
            StepKind.MAKE_SEARCHABLE,
            StepKind.PAGE_NUMBERS,
            StepKind.WATERMARK,
            StepKind.PROTECT,
        ).inOrder()
        assertThat(steps[5]).isEqualTo(AutomationStep.Rename("{title} small"))
        assertThat(steps[6]).isEqualTo(AutomationStep.SendTo("drive"))
        // A step a newer build wrote is kept, so it runs again once the build has it.
        assertThat(steps[7]).isEqualTo(AutomationStep.FileStep("from-a-newer-build", JsonObject(mapOf("x" to JsonPrimitive(1)))))
        assertThat(StepKind.of(steps[7])).isNull()
    }

    @Test
    fun `a recipe runs on a copy as exactly the recipe steps it was`() {
        val automation = AutomationConversion.fromRecipeJson("rec-1", recipeFile, 0, 0)!!

        val back = automation.steps.map(AutomationConversion::recipeStepOf)

        assertThat(back.map { it.first }).containsExactly(
            "compress", "make-searchable", "page-numbers", "watermark", "protect", "rename", "send", "from-a-newer-build",
        ).inOrder()
        assertThat(back[5].second).isEqualTo(JsonObject(mapOf("template" to JsonPrimitive("{title} small"))))
        assertThat(back[6].second).isEqualTo(JsonObject(mapOf("destination" to JsonPrimitive("drive"))))
    }

    @Test
    fun `the document steps a copy takes round-trip through their recipe steps`() {
        val steps = listOf(
            AutomationStep.MoveToFolder(folder),
            AutomationStep.MoveToFolder(null),
            AutomationStep.AddTags(listOf(tag, TagId("t-2"))),
            AutomationStep.RemoveTags(listOf(tag)),
            AutomationStep.SetColor(DocumentColor.PLUM),
            AutomationStep.SetColor(null),
            AutomationStep.SetPinned(false),
            AutomationStep.ReadTotals,
            AutomationStep.AddToExpenses(ExpenseCategoryId("c-food")),
            AutomationStep.AddToExpenses(null),
        )
        steps.forEach { step ->
            val (type, params) = AutomationConversion.recipeStepOf(step)
            assertThat(AutomationConversion.stepOfRecipe(type, params)).isEqualTo(step)
        }
        assertThat(AutomationConversion.recipeStepOf(AutomationStep.AddTags(listOf(tag))).second["tags"])
            .isEqualTo(JsonArray(listOf(JsonPrimitive("t-tax"))))
    }

    @Test
    fun `a file that is not a recipe, or has no name or no steps, converts to nothing`() {
        assertThat(AutomationConversion.fromRecipeJson("x", "not json", 0, 0)).isNull()
        assertThat(AutomationConversion.fromRecipeJson("x", """{"schema":"other","name":"a","steps":[{"type":"rename"}]}""", 0, 0)).isNull()
        assertThat(
            AutomationConversion.fromRecipeJson("x", """{"schema":"openscanner.recipe","name":" ","steps":[{"type":"rename"}]}""", 0, 0),
        )
            .isNull()
        assertThat(AutomationConversion.fromRecipeJson("x", """{"schema":"openscanner.recipe","name":"a","steps":[]}""", 0, 0)).isNull()
    }

    @Test
    fun `the stored shape round-trips exactly, every trigger and every step`() {
        val triggers = listOf(
            AutomationTrigger.Scanned(SourceMode.ID_CARD),
            AutomationTrigger.Imported,
            AutomationTrigger.Finished,
            AutomationTrigger.Scheduled(Cadence.WEEKLY),
            AutomationTrigger.Manual,
            AutomationTrigger.OtherApp,
        )
        val steps = everyAction.map(AutomationConversion::stepOf) + listOf(
            AutomationStep.FileStep("compress", JsonObject(mapOf("maxDpi" to JsonPrimitive(150)))),
            AutomationStep.ReadTotals,
            AutomationStep.AddToExpenses(ExpenseCategoryId("c")),
        )
        triggers.forEach { trigger ->
            val automation = Automation(
                id = AutomationId("a"),
                name = "All of it",
                trigger = trigger,
                conditions = everyCondition,
                steps = steps,
                options = AutomationOptions(stopProcessing = true),
                lastRunAt = 1L,
            )
            assertThat(AutomationCodec.decode(AutomationCodec.encode(automation))).isEqualTo(automation)
        }
        assertThat(AutomationCodec.decode("{nope")).isNull()
    }

    @Test
    fun `a Trash payload of either shape is read as an automation, and a rule never loses its actions`() {
        val asRule = RuleCodec.encodeRule(rule(RuleTrigger.Imported))
        val fromRule = AutomationConversion.fromAutomationOrRuleJson(asRule)!!
        assertThat(fromRule.steps).hasSize(everyAction.size)

        val asAutomation = AutomationCodec.encode(fromRule)
        assertThat(AutomationConversion.fromAutomationOrRuleJson(asAutomation)).isEqualTo(fromRule)
        assertThat(AutomationConversion.fromAutomationOrRuleJson("""{"id":"x"}""")).isNull()
    }

    @Test
    fun `a copy runs the steps that make it before the steps that act on it`() {
        val steps = listOf(
            AutomationStep.SendTo("drive"),
            AutomationStep.FileStep("compress"),
            AutomationStep.AddTags(listOf(tag)),
            AutomationStep.Rename("{title}"),
            AutomationStep.FileStep("page-numbers"),
        )
        assertThat(AutomationConversion.inRunOrder(steps)).containsExactly(
            AutomationStep.FileStep("compress"),
            AutomationStep.Rename("{title}"),
            AutomationStep.FileStep("page-numbers"),
            AutomationStep.SendTo("drive"),
            AutomationStep.AddTags(listOf(tag)),
        ).inOrder()
        val inPlace = listOf(AutomationStep.SendTo("drive"), AutomationStep.Rename("{title}"))
        assertThat(AutomationConversion.inRunOrder(inPlace)).isEqualTo(inPlace)
    }

    @Test
    fun `the shared step list is fourteen steps, and each trigger offers the ones that can work there`() {
        assertThat(StepKind.entries).hasSize(14)
        assertThat(StepKind.offeredFor(AutomationTrigger.Manual)).hasSize(14)
        assertThat(StepKind.offeredFor(AutomationTrigger.Scanned())).containsNoneOf(
            StepKind.MAKE_SMALLER, StepKind.MAKE_SEARCHABLE, StepKind.PAGE_NUMBERS, StepKind.WATERMARK, StepKind.PROTECT,
        )
        assertThat(StepKind.offeredFor(AutomationTrigger.Imported)).contains(StepKind.MAKE_SMALLER)
        assertThat(StepKind.offeredFor(AutomationTrigger.Imported)).doesNotContain(StepKind.PROTECT)
        assertThat(StepKind.offeredFor(AutomationTrigger.OtherApp)).isEmpty()
        assertThat(AutomationCodec.triggerKind(AutomationTrigger.Scanned(SourceMode.BOOK))).isEqualTo("scanned")
    }
}
