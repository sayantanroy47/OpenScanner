// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import app.openscanner.core.domain.recipe.PdfRecipe
import app.openscanner.core.domain.recipe.PdfRecipeCodec
import app.openscanner.core.domain.recipe.RecipeImport
import app.openscanner.core.domain.recipe.RecipeParameter
import app.openscanner.core.domain.recipe.RecipeParameterKind
import app.openscanner.core.domain.recipe.RecipeProblem
import app.openscanner.core.domain.recipe.RecipeStep
import app.openscanner.core.domain.recipe.RecipeStepRegistry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/*
 * The recipe editor's model and the pure rules around it (phase 5.5, FR-WFL-003). The editor holds every field as text, so a value
 * half-typed is kept until it is saved; the executors' own `validate` is what decides whether a recipe may be stored. Nothing here
 * touches Android, so the rules are tested as plain functions.
 */

/** One step as the editor holds it: a [key] that stays the same while the step moves, its [type], and the text in each field. */
data class DraftStep(
    val key: Long,
    val type: String,
    val values: Map<String, String>,
)

/** The recipe being edited: its name and its steps in order. */
data class RecipeDraft(
    val name: String,
    val steps: List<DraftStep>,
)

/** Converts between a recipe and the editor's text, using the parameters each step type declares. */
object RecipeDrafts {
    /** A new step of a type, with each field at its default. A required field with no default starts blank. */
    fun newStep(key: Long, type: String, parameters: List<RecipeParameter>): DraftStep = DraftStep(
        key = key,
        type = type,
        values = parameters.associate { parameter -> parameter.key to defaultText(parameter) },
    )

    /** The editor's draft of a saved recipe. [nextKey] gives each step its key. */
    fun fromRecipe(recipe: PdfRecipe, registry: RecipeStepRegistry, nextKey: () -> Long): RecipeDraft = RecipeDraft(
        name = recipe.name,
        steps = recipe.steps.map { step ->
            val parameters = registry.executorOrNull(step.type)?.parameters.orEmpty()
            DraftStep(key = nextKey(), type = step.type, values = valuesOf(parameters, step.params))
        },
    )

    /** The recipe a draft describes. Fields left blank that are not required take their default, by leaving them out of the JSON. */
    fun toRecipe(draft: RecipeDraft, registry: RecipeStepRegistry): PdfRecipe = PdfRecipe(
        name = draft.name.trim(),
        steps = draft.steps.map { step ->
            val parameters = registry.executorOrNull(step.type)?.parameters.orEmpty()
            RecipeStep(type = step.type, params = paramsOf(parameters, step.values))
        },
    )

    /** The problems the codec finds with a recipe, or none. The same checks a save makes, so the editor can say what to fix. */
    fun problemsOf(recipe: PdfRecipe, registry: RecipeStepRegistry): List<RecipeProblem> =
        (PdfRecipeCodec.decode(PdfRecipeCodec.encode(recipe), registry) as? RecipeImport.Rejected)?.problems.orEmpty()

    /** The JSON object of a step's settings from its field text. A blank field that is not required is left out. */
    fun paramsOf(parameters: List<RecipeParameter>, values: Map<String, String>): JsonObject {
        val entries = parameters.mapNotNull { parameter ->
            val text = values[parameter.key].orEmpty()
            when {
                parameter.kind == RecipeParameterKind.FLAG -> parameter.key to JsonPrimitive(text == TRUE)
                text.isBlank() && !parameter.required -> null
                parameter.kind == RecipeParameterKind.NUMBER ->
                    parameter.key to (text.trim().toIntOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(text))
                else -> parameter.key to JsonPrimitive(text)
            }
        }
        return JsonObject(entries.toMap())
    }

    /** The field text of each parameter from a step's settings; a missing setting takes its default. */
    fun valuesOf(parameters: List<RecipeParameter>, params: JsonObject): Map<String, String> = parameters.associate { parameter ->
        val primitive = params[parameter.key] as? JsonPrimitive
        val text = when (parameter.kind) {
            RecipeParameterKind.FLAG -> (primitive?.booleanOrNull ?: (parameter.default?.booleanOrNull ?: false)).toString()
            else -> primitive?.contentOrNull ?: defaultText(parameter)
        }
        parameter.key to text
    }

    /** The steps with the one keyed [key] moved one place [up] or down; a move past either end changes nothing. */
    fun moved(steps: List<DraftStep>, key: Long, up: Boolean): List<DraftStep> {
        val index = steps.indexOfFirst { it.key == key }
        if (index < 0) return steps
        val target = if (up) index - 1 else index + 1
        if (target !in steps.indices) return steps
        return steps.toMutableList().apply {
            val step = removeAt(index)
            add(target, step)
        }
    }

    /** The text a field starts with: its default, or blank when it has none. */
    fun defaultText(parameter: RecipeParameter): String = when (parameter.kind) {
        RecipeParameterKind.FLAG -> (parameter.default?.booleanOrNull ?: false).toString()
        else -> parameter.default?.contentOrNull.orEmpty()
    }

    const val TRUE: String = "true"
}

/** The string that names a step type in the editor, or null when this build has no name for it: the type is then shown as its own text. */
fun stepLabelRes(type: String): Int? = when (type) {
    "compress" -> R.string.os_feature_recipes_impl_step_compress
    "rename" -> R.string.os_feature_recipes_impl_step_rename
    "protect" -> R.string.os_feature_recipes_impl_step_protect
    "make-searchable" -> R.string.os_feature_recipes_impl_step_make_searchable
    "page-numbers" -> R.string.os_feature_recipes_impl_step_page_numbers
    "watermark" -> R.string.os_feature_recipes_impl_step_watermark
    "send" -> R.string.os_feature_recipes_impl_step_send
    else -> null
}

/** The string that names a setting in the editor, by its key in the step's JSON. */
fun paramLabelRes(key: String): Int? = when (key) {
    "maxDpi" -> R.string.os_feature_recipes_impl_param_max_dpi
    "jpegQuality" -> R.string.os_feature_recipes_impl_param_jpeg_quality
    "colorMode" -> R.string.os_feature_recipes_impl_param_color_mode
    "subsetFonts" -> R.string.os_feature_recipes_impl_param_subset_fonts
    "objectStreams" -> R.string.os_feature_recipes_impl_param_object_streams
    "dropThumbnails" -> R.string.os_feature_recipes_impl_param_drop_thumbnails
    "print" -> R.string.os_feature_recipes_impl_param_print
    "copy" -> R.string.os_feature_recipes_impl_param_copy
    "modify" -> R.string.os_feature_recipes_impl_param_modify
    "annotate" -> R.string.os_feature_recipes_impl_param_annotate
    "template" -> R.string.os_feature_recipes_impl_param_template
    "mode" -> R.string.os_feature_recipes_impl_param_mode
    "format" -> R.string.os_feature_recipes_impl_param_format
    "position" -> R.string.os_feature_recipes_impl_param_position
    "startAt" -> R.string.os_feature_recipes_impl_param_start_at
    "size" -> R.string.os_feature_recipes_impl_param_size
    "skipFirst" -> R.string.os_feature_recipes_impl_param_skip_first
    "text" -> R.string.os_feature_recipes_impl_param_text
    "strength" -> R.string.os_feature_recipes_impl_param_strength
    "destination" -> R.string.os_feature_recipes_impl_param_destination
    else -> null
}

/** The string that names one choice of a setting. The values are unique across settings, so one table serves them all. */
fun choiceLabelRes(value: String): Int? = when (value) {
    "keep" -> R.string.os_feature_recipes_impl_choice_keep
    "grayscale" -> R.string.os_feature_recipes_impl_choice_grayscale
    "blackAndWhite" -> R.string.os_feature_recipes_impl_choice_black_and_white
    "skipText" -> R.string.os_feature_recipes_impl_choice_skip_text
    "redoBad" -> R.string.os_feature_recipes_impl_choice_redo_bad
    "force" -> R.string.os_feature_recipes_impl_choice_force
    "bottom-center" -> R.string.os_feature_recipes_impl_choice_bottom_center
    "bottom-left" -> R.string.os_feature_recipes_impl_choice_bottom_left
    "bottom-right" -> R.string.os_feature_recipes_impl_choice_bottom_right
    "top-center" -> R.string.os_feature_recipes_impl_choice_top_center
    "top-left" -> R.string.os_feature_recipes_impl_choice_top_left
    "top-right" -> R.string.os_feature_recipes_impl_choice_top_right
    "light" -> R.string.os_feature_recipes_impl_choice_light
    "medium" -> R.string.os_feature_recipes_impl_choice_medium
    "dark" -> R.string.os_feature_recipes_impl_choice_dark
    else -> null
}

/** A problem as one line for a person, as a string resource and its format arguments. */
data class ProblemText(val resId: Int, val args: List<Any>)

/** The line that says what is wrong with a recipe. Every codec problem has one. */
fun problemText(problem: RecipeProblem): ProblemText = when (problem) {
    RecipeProblem.NotJson -> ProblemText(R.string.os_feature_recipes_impl_problem_not_json, emptyList())
    is RecipeProblem.WrongSchema -> ProblemText(R.string.os_feature_recipes_impl_problem_wrong_schema, emptyList())
    is RecipeProblem.UnsupportedVersion -> ProblemText(R.string.os_feature_recipes_impl_problem_version, listOf(problem.found))
    RecipeProblem.NoName -> ProblemText(R.string.os_feature_recipes_impl_problem_no_name, emptyList())
    is RecipeProblem.NameTooLong ->
        ProblemText(R.string.os_feature_recipes_impl_problem_name_long, listOf(problem.length, PdfRecipeCodec.MAX_NAME_LENGTH))
    RecipeProblem.NoSteps -> ProblemText(R.string.os_feature_recipes_impl_problem_no_steps, emptyList())
    is RecipeProblem.TooManySteps ->
        ProblemText(R.string.os_feature_recipes_impl_problem_too_many, listOf(PdfRecipeCodec.MAX_STEPS, problem.count))
    is RecipeProblem.UnknownStep -> ProblemText(R.string.os_feature_recipes_impl_problem_unknown_step, listOf(problem.index + 1, problem.type))
    is RecipeProblem.BadStepParams ->
        ProblemText(R.string.os_feature_recipes_impl_problem_bad_params, listOf(problem.index + 1, problem.type, problem.reason))
}

/** The line that says why a step of a run failed, from the reason key the engine and the steps record. */
fun reasonRes(reasonKey: String?): Int = when (reasonKey) {
    "recipe_pdf_unreadable", "recipe_source_unreadable", "recipe_unreadable" -> R.string.os_feature_recipes_impl_reason_unreadable
    "recipe_password_missing" -> R.string.os_feature_recipes_impl_reason_password
    "recipe_protect_failed", "recipe_compress_failed", "recipe_searchable_failed" -> R.string.os_feature_recipes_impl_reason_failed
    "recipe_stamp_failed", "recipe_publish_failed", "recipe_step_failed" -> R.string.os_feature_recipes_impl_reason_failed
    "recipe_ocr_unavailable" -> R.string.os_feature_recipes_impl_reason_ocr
    "recipe_stamp_missing_glyph" -> R.string.os_feature_recipes_impl_reason_glyph
    "recipe_stamp_font_missing" -> R.string.os_feature_recipes_impl_reason_font
    "recipe_send_no_destination", "recipe_send_no_document" -> R.string.os_feature_recipes_impl_reason_send
    "recipe_rename_template", "recipe_rename_empty" -> R.string.os_feature_recipes_impl_reason_rename
    "recipe_compress_settings", "recipe_searchable_settings", "recipe_stamp_settings" -> R.string.os_feature_recipes_impl_reason_settings
    "recipe_unknown_step" -> R.string.os_feature_recipes_impl_reason_unknown_step
    "recipe_work_file_missing" -> R.string.os_feature_recipes_impl_reason_work_missing
    else -> R.string.os_feature_recipes_impl_reason_other
}
