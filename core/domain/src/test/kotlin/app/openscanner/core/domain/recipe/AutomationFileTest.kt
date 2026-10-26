// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import app.openscanner.core.domain.recipe.steps.CompressStepExecutor
import app.openscanner.core.domain.recipe.steps.MakeSearchableStepExecutor
import app.openscanner.core.domain.recipe.steps.PageNumbersStepExecutor
import app.openscanner.core.domain.recipe.steps.ProtectStepExecutor
import app.openscanner.core.domain.recipe.steps.RenameStepExecutor
import app.openscanner.core.domain.recipe.steps.WatermarkStepExecutor
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationStepTypes
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TagId
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

/**
 * The automation file (R.7, D10): export writes the new shape with its format version, import reads that shape and the recipe files
 * of phase 5.5, and every step is checked against the steps this build has. The copy recipe an automation runs is its steps as recipe
 * steps, in run order.
 */
class AutomationFileTest {
    private val log = mutableListOf<String>()
    private val registry = RecipeStepRegistry(
        listOf(
            object : RecipeStepExecutor by ScriptedStep("compress", log) {
                override fun validate(params: JsonObject): String? = if (params["maxDpi"] == null) "maxDpi is required" else null
            },
            ScriptedStep("rename", log),
            ScriptedStep("send", log),
        ),
    )
    private var ids = 0

    private fun decode(text: String) = AutomationFileCodec.decode(text, registry, newId = { AutomationId("new-${++ids}") }, now = { 7L })

    private val compress = AutomationStep.FileStep("compress", JsonObject(mapOf("maxDpi" to JsonPrimitive(150))))

    @Test
    fun `an exported automation imports back as the same automation under a new id, switched off for review`() {
        val automation = Automation(
            id = AutomationId("a1"),
            name = "Receipts",
            trigger = AutomationTrigger.Scanned(SourceMode.RECEIPT),
            conditions = RuleCondition.Group(items = listOf(RuleCondition.TextContains(terms = "Lidl"))),
            steps = listOf(AutomationStep.ReadTotals, AutomationStep.AddTags(listOf(TagId("t")))),
            lastRunAt = 3L,
            createdAt = 1L,
            updatedAt = 2L,
        )

        val text = AutomationFileCodec.encode(automation)

        assertThat(text).contains("\"schema\": \"openscanner.automation\"")
        assertThat(text).contains("\"formatVersion\": 1")
        val imported = (decode(text) as AutomationImport.Imported).automation
        assertThat(imported).isEqualTo(
            automation.copy(id = AutomationId("new-1"), enabled = false, lastRunAt = null, createdAt = 7L, updatedAt = 7L),
        )
    }

    @Test
    fun `a recipe file made before R7 imports as I tap Run with its steps`() {
        val recipe = PdfRecipeCodec.encode(
            PdfRecipe(
                name = "Archive",
                steps = listOf(
                    RecipeStep("send", JsonObject(mapOf("destination" to JsonPrimitive("drive")))),
                    RecipeStep("compress", compress.params),
                    RecipeStep("rename", JsonObject(mapOf("template" to JsonPrimitive("{title}")))),
                ),
            ),
        )

        val imported = (decode(recipe) as AutomationImport.Imported).automation

        assertThat(imported.trigger).isEqualTo(AutomationTrigger.Manual)
        assertThat(imported.name).isEqualTo("Archive")
        assertThat(imported.steps).containsExactly(compress, AutomationStep.Rename("{title}"), AutomationStep.SendTo("drive")).inOrder()
    }

    @Test
    fun `a recipe file with a problem is refused with the recipe codec's reasons`() {
        val bad = PdfRecipeCodec.encode(PdfRecipe(name = "Bad", steps = listOf(RecipeStep("compress"))))

        val rejected = decode(bad) as AutomationImport.Rejected

        assertThat(rejected.problems).containsExactly(RecipeProblem.BadStepParams(0, "compress", "maxDpi is required"))
    }

    @Test
    fun `an automation file is checked step by step, and a newer format is refused`() {
        val unknown = Automation(
            id = AutomationId("a"),
            name = "",
            trigger = AutomationTrigger.Manual,
            steps = listOf(AutomationStep.FileStep("from-the-future"), AutomationStep.FileStep("compress")),
        )
        val problems = (decode(AutomationFileCodec.encode(unknown)) as AutomationImport.Rejected).problems
        assertThat(problems).containsExactly(
            RecipeProblem.NoName,
            RecipeProblem.UnknownStep(0, "from-the-future"),
            RecipeProblem.BadStepParams(1, "compress", "maxDpi is required"),
        )

        val newer = AutomationFileCodec.encode(unknown.copy(name = "x")).replace("\"formatVersion\": 1", "\"formatVersion\": 99")
        assertThat((decode(newer) as AutomationImport.Rejected).problems).containsExactly(RecipeProblem.UnsupportedVersion(99))
    }

    @Test
    fun `a file that is neither is refused, and so is the other apps' trigger`() {
        assertThat((decode("not json") as AutomationImport.Rejected).problems).containsExactly(RecipeProblem.NotJson)
        assertThat((decode("""{"schema":"something"}""") as AutomationImport.Rejected).problems)
            .containsExactly(RecipeProblem.WrongSchema("something"))
        val apps = Automation(id = AutomationId("o"), name = "Apps", trigger = AutomationTrigger.OtherApp)
        assertThat(decode(AutomationFileCodec.encode(apps))).isInstanceOf(AutomationImport.Rejected::class.java)
    }

    @Test
    fun `the copy recipe is the steps in run order, named within the recipe limit`() {
        val automation = Automation(
            id = AutomationId("a"),
            name = "x".repeat(200),
            trigger = AutomationTrigger.Manual,
            steps = listOf(AutomationStep.SendTo("drive"), compress),
        )

        val recipe = RecipeLibrary.recipeOf(automation)

        assertThat(recipe.name).hasLength(PdfRecipeCodec.MAX_NAME_LENGTH)
        assertThat(recipe.steps.map { it.type }).containsExactly("compress", "send").inOrder()
        assertThat(recipe.steps[1].params).isEqualTo(JsonObject(mapOf("destination" to JsonPrimitive("drive"))))
        assertThat(PdfRecipeCodec.decode(PdfRecipeCodec.encode(recipe), registry)).isInstanceOf(RecipeImport.Imported::class.java)
    }

    @Test
    fun `the automation step types are the recipe executors' own`() {
        assertThat(AutomationStepTypes.COMPRESS).isEqualTo(CompressStepExecutor.TYPE)
        assertThat(AutomationStepTypes.PROTECT).isEqualTo(ProtectStepExecutor.TYPE)
        assertThat(AutomationStepTypes.RENAME).isEqualTo(RenameStepExecutor.TYPE)
        assertThat(AutomationStepTypes.MAKE_SEARCHABLE).isEqualTo(MakeSearchableStepExecutor.TYPE)
        assertThat(AutomationStepTypes.PAGE_NUMBERS).isEqualTo(PageNumbersStepExecutor.TYPE)
        assertThat(AutomationStepTypes.WATERMARK).isEqualTo(WatermarkStepExecutor.TYPE)
        // The send step lives in the sending feature; its type is the one recipe files have always used.
        assertThat(AutomationStepTypes.SEND).isEqualTo("send")
    }
}
