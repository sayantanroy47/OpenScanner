// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

/** The JSON codec of a recipe: its schema, version, name, steps and each step's parameters (phase 5.5, FR-WFL-003). */
class PdfRecipeCodecTest {
    private val log = mutableListOf<String>()

    /** A registry with two steps: `compress` rejects a missing `maxDpi`, and `plain` accepts anything. */
    private val registry = RecipeStepRegistry(
        listOf(
            ScriptedStep("compress", log, validation = null),
            ScriptedStep("plain", log, validation = null),
        ),
    )

    private val strictRegistry = RecipeStepRegistry(
        listOf(
            object : RecipeStepExecutor by ScriptedStep("compress", log) {
                override fun validate(params: JsonObject): String? =
                    if (params["maxDpi"] == null) "maxDpi is required" else null
            },
        ),
    )

    private fun pdfRecipe(name: String = "Archive", steps: List<RecipeStep> = listOf(RecipeStep("plain"))) = PdfRecipe(name, steps)

    @Test
    fun `a recipe encodes to a schema-tagged JSON file and decodes back to the same recipe`() {
        val recipe = pdfRecipe(
            steps = listOf(
                RecipeStep("compress", JsonObject(mapOf("maxDpi" to JsonPrimitive(150), "jpegQuality" to JsonPrimitive(70)))),
                RecipeStep("plain"),
            ),
        )

        val text = PdfRecipeCodec.encode(recipe)
        val decoded = PdfRecipeCodec.decode(text, registry)

        assertThat(text).contains("\"schema\": \"openscanner.recipe\"")
        assertThat(text).contains("\"schemaVersion\": 1")
        assertThat(decoded).isEqualTo(RecipeImport.Imported(recipe))
    }

    @Test
    fun `text that is not JSON is rejected as not JSON`() {
        assertThat(PdfRecipeCodec.decode("not a recipe", registry)).isEqualTo(RecipeImport.Rejected(listOf(RecipeProblem.NotJson)))
    }

    @Test
    fun `a JSON array, rather than an object, is rejected as not JSON`() {
        assertThat(PdfRecipeCodec.decode("[1, 2]", registry)).isEqualTo(RecipeImport.Rejected(listOf(RecipeProblem.NotJson)))
    }

    @Test
    fun `a file with another schema name is rejected and names what it found`() {
        val text = """{"schema": "something.else", "schemaVersion": 1, "name": "x", "steps": [{"type": "plain"}]}"""

        val result = PdfRecipeCodec.decode(text, registry) as RecipeImport.Rejected

        assertThat(result.problems).containsExactly(RecipeProblem.WrongSchema("something.else"))
    }

    @Test
    fun `a file from a newer version of the app is refused, never guessed at`() {
        val text = """{"schema": "openscanner.recipe", "schemaVersion": 2, "name": "x", "steps": [{"type": "plain"}]}"""

        val result = PdfRecipeCodec.decode(text, registry) as RecipeImport.Rejected

        assertThat(result.problems).containsExactly(RecipeProblem.UnsupportedVersion(2))
    }

    @Test
    fun `a file with no version is refused as an unsupported version`() {
        val text = """{"schema": "openscanner.recipe", "name": "x", "steps": [{"type": "plain"}]}"""

        val result = PdfRecipeCodec.decode(text, registry) as RecipeImport.Rejected

        assertThat(result.problems).containsExactly(RecipeProblem.UnsupportedVersion(0))
    }

    @Test
    fun `a blank name and a name over the limit are each reported`() {
        @Suppress("ktlint:standard:max-line-length")
        val blank = PdfRecipeCodec.decode("""{"schema":"openscanner.recipe","schemaVersion":1,"name":"  ","steps":[{"type":"plain"}]}""", registry)
        val long = "x".repeat(PdfRecipeCodec.MAX_NAME_LENGTH + 1)
        val tooLong = PdfRecipeCodec.decode(
            """{"schema":"openscanner.recipe","schemaVersion":1,"name":"$long","steps":[{"type":"plain"}]}""",
            registry,
        )

        assertThat((blank as RecipeImport.Rejected).problems).containsExactly(RecipeProblem.NoName)
        assertThat((tooLong as RecipeImport.Rejected).problems)
            .containsExactly(RecipeProblem.NameTooLong(PdfRecipeCodec.MAX_NAME_LENGTH + 1))
    }

    @Test
    fun `a recipe with no steps is rejected`() {
        val text = """{"schema":"openscanner.recipe","schemaVersion":1,"name":"x","steps":[]}"""

        assertThat((PdfRecipeCodec.decode(text, registry) as RecipeImport.Rejected).problems).containsExactly(RecipeProblem.NoSteps)
    }

    @Test
    fun `a recipe with more steps than the limit is rejected with the count`() {
        val steps = (1..PdfRecipeCodec.MAX_STEPS + 1).joinToString(",") { """{"type":"plain"}""" }
        val text = """{"schema":"openscanner.recipe","schemaVersion":1,"name":"x","steps":[$steps]}"""

        val problems = (PdfRecipeCodec.decode(text, registry) as RecipeImport.Rejected).problems

        assertThat(problems).containsExactly(RecipeProblem.TooManySteps(PdfRecipeCodec.MAX_STEPS + 1))
    }

    @Test
    fun `an unknown step type is reported with its position`() {
        val text = """{"schema":"openscanner.recipe","schemaVersion":1,"name":"x","steps":[{"type":"plain"},{"type":"teleport"}]}"""

        val problems = (PdfRecipeCodec.decode(text, registry) as RecipeImport.Rejected).problems

        assertThat(problems).containsExactly(RecipeProblem.UnknownStep(1, "teleport"))
    }

    @Test
    fun `a step with bad parameters is reported with the executor's reason, and every other problem is still reported`() {
        @Suppress("ktlint:standard:max-line-length")
        val text = """{"schema":"openscanner.recipe","schemaVersion":1,"name":"","steps":[{"type":"compress","params":{}},{"type":"nope"}]}"""

        val problems = (PdfRecipeCodec.decode(text, strictRegistry) as RecipeImport.Rejected).problems

        assertThat(problems).containsExactly(
            RecipeProblem.NoName,
            RecipeProblem.BadStepParams(0, "compress", "maxDpi is required"),
            RecipeProblem.UnknownStep(1, "nope"),
        ).inOrder()
    }

    @Test
    fun `a step without a type is an unknown step, not a crash`() {
        val text = """{"schema":"openscanner.recipe","schemaVersion":1,"name":"x","steps":[{"params":{}}]}"""

        val problems = (PdfRecipeCodec.decode(text, registry) as RecipeImport.Rejected).problems

        assertThat(problems).containsExactly(RecipeProblem.UnknownStep(0, ""))
    }

    @Test
    fun `a step without parameters decodes with empty parameters`() {
        val text = """{"schema":"openscanner.recipe","schemaVersion":1,"name":"x","steps":[{"type":"plain"}]}"""

        val decoded = PdfRecipeCodec.decode(text, registry) as RecipeImport.Imported

        assertThat(decoded.recipe.steps.single().params).isEqualTo(JsonObject(emptyMap()))
    }

    @Test
    fun `a schema version as text rather than a number is refused`() {
        val text = """{"schema":"openscanner.recipe","schemaVersion":"1","name":"x","steps":[{"type":"plain"}]}"""

        val problems = (PdfRecipeCodec.decode(text, registry) as RecipeImport.Rejected).problems

        assertThat(problems).containsExactly(RecipeProblem.UnsupportedVersion(0))
    }

    @Test
    fun `a registry with two executors of one type is refused when it is built`() {
        var refused = false
        try {
            RecipeStepRegistry(listOf(ScriptedStep("plain", log), ScriptedStep("plain", log)))
        } catch (expected: IllegalArgumentException) {
            refused = true
        }
        assertThat(refused).isTrue()
    }

    @Test
    fun `the registry finds the executors it was given by type`() {
        assertThat(registry.types).containsExactly("compress", "plain")
        assertThat(registry.executorOrNull("plain")).isNotNull()
        assertThat(registry.executorOrNull("missing")).isNull()
    }
}
