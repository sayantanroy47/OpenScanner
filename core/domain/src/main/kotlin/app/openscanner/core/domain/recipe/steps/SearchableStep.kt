// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe.steps

import app.openscanner.core.domain.pdf.PdfStructureActions
import app.openscanner.core.domain.pdf.SearchableResult
import app.openscanner.core.domain.recipe.RecipeParameter
import app.openscanner.core.domain.recipe.RecipeParameterKind
import app.openscanner.core.domain.recipe.RecipeStepExecutor
import app.openscanner.core.domain.recipe.StepContext
import app.openscanner.core.domain.recipe.StepOutcome
import app.openscanner.engine.pdf.searchable.SearchableMode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.Locale

/**
 * Makes the document searchable (FR-OCR-015, phase 5.5) through the same use case as the PDF structure tab (5.2, [PdfStructureActions]).
 * The one parameter, `mode`, is the pages to read: "skipText" (the default: only pages with no text), "redoBad" (pages whose text is
 * unusable as well) or "force" (every page is read again). The language is the device's.
 *
 * A recipe has no sidecar files, so the step writes none. The backup the edit keeps beside the working file is removed here: the source
 * document is never changed by a run, so a backup of the working copy is not needed.
 */
class MakeSearchableStepExecutor(
    private val actions: PdfStructureActions,
) : RecipeStepExecutor {
    override val type: String = TYPE

    override val parameters: List<RecipeParameter> = listOf(
        RecipeParameter("mode", RecipeParameterKind.CHOICE, default = JsonPrimitive(MODE_SKIP_TEXT), options = MODES),
    )

    override fun validate(params: JsonObject): String? = params.choiceProblem("mode", MODES)

    override suspend fun run(context: StepContext, params: JsonObject): StepOutcome {
        val mode = modeOf(params) ?: return StepOutcome.Failed(REASON_BAD_SETTINGS)
        val result = actions.makeSearchable(
            file = context.workFile,
            mode = mode,
            languageTags = listOf(Locale.getDefault().toLanguageTag()),
        )
        File(context.workFile.parentFile, "${context.workFile.name}.before").delete()
        return outcomeOf(result)
    }

    companion object {
        const val TYPE: String = "make-searchable"
        const val MODE_SKIP_TEXT = "skipText"
        const val MODE_REDO_BAD = "redoBad"
        const val MODE_FORCE = "force"
        val MODES: List<String> = listOf(MODE_SKIP_TEXT, MODE_REDO_BAD, MODE_FORCE)
        const val REASON_BAD_SETTINGS = "recipe_searchable_settings"
        const val REASON_SEARCHABLE_FAILED = "recipe_searchable_failed"
        const val REASON_OCR_UNAVAILABLE = "recipe_ocr_unavailable"

        /** The mode a step's parameters name, or null when the value is not one of [MODES]. An absent value is the default. */
        internal fun modeOf(params: JsonObject): SearchableMode? = when ((params["mode"] as? JsonPrimitive)?.content ?: MODE_SKIP_TEXT) {
            MODE_SKIP_TEXT -> SearchableMode.SKIP_PAGES_WITH_TEXT
            MODE_REDO_BAD -> SearchableMode.REDO_BAD_LAYER
            MODE_FORCE -> SearchableMode.FORCE
            else -> null
        }

        /**
         * What the step reports for the use case's answer. A document that already had the text the mode keeps is done; a page that could
         * not be read is not a failure of the document, which is searchable as far as it could be made.
         */
        internal fun outcomeOf(result: SearchableResult): StepOutcome = when (result) {
            is SearchableResult.Done, SearchableResult.NothingToDo -> {
                StepOutcome.Succeeded()
            }

            is SearchableResult.Failed -> {
                StepOutcome.Failed(if (result.reasonKey == "ocr_unavailable") REASON_OCR_UNAVAILABLE else REASON_SEARCHABLE_FAILED)
            }
        }
    }
}
