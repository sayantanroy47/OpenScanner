// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import app.openscanner.core.domain.recipe.PdfRecipe
import app.openscanner.core.domain.recipe.PdfRecipeCodec
import app.openscanner.core.domain.recipe.RecipeProblem
import app.openscanner.core.domain.recipe.RecipeStep
import app.openscanner.core.domain.recipe.steps.RenameStepExecutor
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.junit.Test

/** The editor's rules as plain functions: text to settings and back, the order of steps, and the words each problem gets. */
class RecipeDraftTest {
    private val registry = testRegistry()
    private val compressParams = registry.executorOrNull("compress")!!.parameters
    private val renameParams = registry.executorOrNull("rename")!!.parameters
    private val numberParams = registry.executorOrNull("page-numbers")!!.parameters

    @Test
    fun `a new step starts with each setting at its default, and a required setting with no default starts blank`() {
        val step = RecipeDrafts.newStep(key = 1L, type = "compress", parameters = compressParams)

        assertThat(step.values["maxDpi"]).isEmpty()
        assertThat(step.values["jpegQuality"]).isEmpty()
        assertThat(step.values["colorMode"]).isEqualTo("keep")
        assertThat(step.values["subsetFonts"]).isEqualTo("false")
    }

    @Test
    fun `a number is written as a whole number, and a flag as true or false`() {
        val json = RecipeDrafts.paramsOf(
            compressParams,
            mapOf("maxDpi" to "150", "jpegQuality" to "70", "colorMode" to "grayscale", "subsetFonts" to "true"),
        )

        assertThat(json["maxDpi"]).isEqualTo(JsonPrimitive(150))
        assertThat((json["subsetFonts"] as JsonPrimitive).booleanOrNull).isTrue()
        assertThat((json["colorMode"] as JsonPrimitive).contentOrNull).isEqualTo("grayscale")
    }

    @Test
    fun `a number that is not a number is kept as text, so the step's own check names it`() {
        val json = RecipeDrafts.paramsOf(compressParams, mapOf("maxDpi" to "lots", "jpegQuality" to "70"))

        val value = json["maxDpi"] as JsonPrimitive
        assertThat(value.isString).isTrue()
        assertThat(value.contentOrNull).isEqualTo("lots")
    }

    @Test
    fun `a blank setting that is not required is left out, so its default applies`() {
        val json = RecipeDrafts.paramsOf(numberParams, mapOf("format" to "", "position" to "bottom-center", "startAt" to "", "size" to "10"))

        assertThat(json.containsKey("format")).isFalse()
        assertThat(json.containsKey("startAt")).isFalse()
        assertThat((json["size"] as JsonPrimitive).intOrNull).isEqualTo(10)
    }

    @Test
    fun `a blank required setting is kept, so the step refuses the recipe with its reason`() {
        val json = RecipeDrafts.paramsOf(renameParams, mapOf("template" to ""))

        assertThat((json["template"] as JsonPrimitive).contentOrNull).isEqualTo("")
        assertThat(RenameStepExecutor().validate(json)).isEqualTo("template is empty")
    }

    @Test
    fun `the settings of a saved step read back as text, and a missing one takes its default`() {
        val params = JsonObject(mapOf("maxDpi" to JsonPrimitive(300), "colorMode" to JsonPrimitive("blackAndWhite")))

        val values = RecipeDrafts.valuesOf(compressParams, params)

        assertThat(values["maxDpi"]).isEqualTo("300")
        assertThat(values["colorMode"]).isEqualTo("blackAndWhite")
        assertThat(values["objectStreams"]).isEqualTo("false")
        assertThat(values["jpegQuality"]).isEmpty()
    }

    @Test
    fun `a recipe and its draft convert both ways, and the name is trimmed`() {
        val recipe = PdfRecipe(
            name = "  Archive  ",
            steps = listOf(RecipeStep("rename", JsonObject(mapOf("template" to JsonPrimitive("{title}"))))),
        )
        var key = 0L
        val draft = RecipeDrafts.fromRecipe(recipe, registry) { ++key }

        assertThat(draft.steps.single().values["template"]).isEqualTo("{title}")
        val back = RecipeDrafts.toRecipe(draft, registry)
        assertThat(back.name).isEqualTo("Archive")
        assertThat(back.steps.single().params["template"]).isEqualTo(JsonPrimitive("{title}"))
    }

    @Test
    fun `a step moves past its neighbour, and a move past either end changes nothing`() {
        val steps = listOf(
            RecipeDrafts.newStep(1L, "rename", renameParams),
            RecipeDrafts.newStep(2L, "compress", compressParams),
            RecipeDrafts.newStep(3L, "page-numbers", numberParams),
        )

        assertThat(RecipeDrafts.moved(steps, key = 2L, up = true).map { it.key }).containsExactly(2L, 1L, 3L).inOrder()
        assertThat(RecipeDrafts.moved(steps, key = 2L, up = false).map { it.key }).containsExactly(1L, 3L, 2L).inOrder()
        assertThat(RecipeDrafts.moved(steps, key = 1L, up = true)).isEqualTo(steps)
        assertThat(RecipeDrafts.moved(steps, key = 3L, up = false)).isEqualTo(steps)
        assertThat(RecipeDrafts.moved(steps, key = 99L, up = true)).isEqualTo(steps)
    }

    @Test
    fun `a recipe with no name or no steps reports those problems, and a valid one reports none`() {
        val empty = RecipeDrafts.problemsOf(PdfRecipe(name = "  ", steps = emptyList()), registry)
        assertThat(empty).contains(RecipeProblem.NoName)
        assertThat(empty).contains(RecipeProblem.NoSteps)

        val valid = PdfRecipe("ok", listOf(RecipeStep("rename", JsonObject(mapOf("template" to JsonPrimitive("{title}"))))))
        assertThat(RecipeDrafts.problemsOf(valid, registry)).isEmpty()
    }

    @Test
    fun `a step with a missing required setting reports which step and why`() {
        val recipe = PdfRecipe(
            name = "Shrink",
            steps = listOf(RecipeStep("compress", RecipeDrafts.paramsOf(compressParams, mapOf("maxDpi" to "", "jpegQuality" to "70")))),
        )

        assertThat(RecipeDrafts.problemsOf(recipe, registry))
            .containsExactly(RecipeProblem.BadStepParams(0, "compress", "maxDpi is required"))
    }

    @Test
    fun `the editor uses the codec's limits`() {
        assertThat(PdfRecipeCodec.MAX_STEPS).isEqualTo(20)
        assertThat(PdfRecipeCodec.MAX_NAME_LENGTH).isEqualTo(80)
    }

    @Test
    fun `every built-in step type, setting and choice has a name in the editor`() {
        registry.executors.forEach { executor ->
            assertThat(stepLabelRes(executor.type)).isNotNull()
            executor.parameters.forEach { parameter ->
                assertThat(paramLabelRes(parameter.key)).isNotNull()
                parameter.options.forEach { option -> assertThat(choiceLabelRes(option)).isNotNull() }
            }
        }
        assertThat(stepLabelRes("no-such-step")).isNull()
        assertThat(choiceLabelRes("no-such-choice")).isNull()
    }

    @Test
    fun `a problem names its step and its reason in its arguments`() {
        val unknown = problemText(RecipeProblem.UnknownStep(index = 2, type = "ocr"))
        assertThat(unknown.args).containsExactly(3, "ocr").inOrder()

        val tooMany = problemText(RecipeProblem.TooManySteps(count = 25))
        assertThat(tooMany.args).containsExactly(PdfRecipeCodec.MAX_STEPS, 25).inOrder()

        val bad = problemText(RecipeProblem.BadStepParams(index = 0, type = "rename", reason = "template is empty"))
        assertThat(bad.args).containsExactly(1, "rename", "template is empty").inOrder()
    }

    @Test
    fun `each reason key the steps record has its own line, and an unknown key gets the general one`() {
        assertThat(reasonRes("recipe_password_missing")).isEqualTo(R.string.os_feature_recipes_impl_reason_password)
        assertThat(reasonRes("recipe_source_unreadable")).isEqualTo(R.string.os_feature_recipes_impl_reason_unreadable)
        assertThat(reasonRes("recipe_stamp_missing_glyph")).isEqualTo(R.string.os_feature_recipes_impl_reason_glyph)
        assertThat(reasonRes("recipe_work_file_missing")).isEqualTo(R.string.os_feature_recipes_impl_reason_work_missing)
        assertThat(reasonRes("something_new")).isEqualTo(R.string.os_feature_recipes_impl_reason_other)
        assertThat(reasonRes(null)).isEqualTo(R.string.os_feature_recipes_impl_reason_other)
    }

    @Test
    fun `an export file name is the recipe name with unusable characters replaced`() {
        assertThat(RecipesViewModel.exportFileName("A/B: c?")).isEqualTo("A-B- c-.json")
        assertThat(RecipesViewModel.exportFileName("   ")).isEqualTo("recipe.json")
        assertThat(RecipesViewModel.exportFileName("Monthly_report-2026")).isEqualTo("Monthly_report-2026.json")
    }
}
