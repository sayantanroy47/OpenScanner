// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe.steps

import app.openscanner.core.domain.recipe.RecipeParameter
import app.openscanner.core.domain.recipe.RecipeParameterKind
import app.openscanner.core.domain.recipe.RecipeStepExecutor
import app.openscanner.core.domain.recipe.StepContext
import app.openscanner.core.domain.recipe.StepOutcome
import app.openscanner.core.model.findAllIn
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfRgb
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The geometry and words of the stamp steps (phase 5.5): where a page number or a watermark goes, and what the number says. Pure, so the
 * placement can be tested without a PDF.
 *
 * The text is placed by an estimated width, [GLYPH_EM] of the size for each character. Mona Sans is close to that for digits and
 * lower-case letters, so a centred number sits centred to within a few points; the step does not measure the font.
 */
object PageStamps {
    /** An estimate of one character's advance, as a share of the font size. */
    const val GLYPH_EM: Float = 0.6f

    /** The distance from the page edge to a page number, in points. */
    const val MARGIN_PT: Float = 36f

    /** The tokens a page-number format may use. */
    val TOKENS: Set<String> = setOf("page", "pages")

    /** The most characters a page-number format may have. */
    const val MAX_FORMAT_LENGTH: Int = 40

    /** The number a page prints: the format with [page] and [pages] replaced. */
    fun pageNumberText(format: String, page: Int, pages: Int): String =
        format.replace("{page}", page.toString()).replace("{pages}", pages.toString())

    /** Why a page-number format cannot be used, or null: it needs `{page}`, uses only known tokens, and is not too long. */
    fun formatProblem(format: String): String? = when {
        format.isBlank() -> {
            "format is empty"
        }

        format.length > MAX_FORMAT_LENGTH -> {
            "format is longer than $MAX_FORMAT_LENGTH characters"
        }

        !format.contains("{page}") -> {
            "format must contain {page}"
        }

        else -> {
            val unknown = TOKEN.findAllIn(format).map { it.groupValues[1] }.firstOrNull { it !in TOKENS }
            unknown?.let { "format has an unknown token {$it}" }
        }
    }

    /** The estimated width of [text] at [sizePt]. */
    fun estimatedWidth(text: String, sizePt: Float): Float = text.length * sizePt * GLYPH_EM

    /**
     * Where a page number's baseline starts, in page space (points, origin at the top left, y down), for [position] ("bottom-left",
     * "bottom-center", "bottom-right", "top-left", "top-center" or "top-right"), on a page of [widthPt] by [heightPt].
     */
    fun numberOrigin(position: String, widthPt: Float, heightPt: Float, textWidth: Float, sizePt: Float): Pair<Float, Float> {
        val x = when {
            position.endsWith("left") -> MARGIN_PT
            position.endsWith("right") -> widthPt - MARGIN_PT - textWidth
            else -> (widthPt - textWidth) / 2f
        }
        val y = if (position.startsWith("top")) MARGIN_PT + sizePt else heightPt - MARGIN_PT
        return x to y
    }

    /** Where a watermark's baseline starts: centred on the page, a little under its middle so the cap height is centred. */
    fun watermarkOrigin(widthPt: Float, heightPt: Float, textWidth: Float, sizePt: Float): Pair<Float, Float> =
        (widthPt - textWidth) / 2f to heightPt / 2f + sizePt * CAP_CENTRE

    /** The share of the font size a centred capital sits above its baseline. */
    private const val CAP_CENTRE: Float = 0.35f

    /** The grey a watermark is drawn in, by strength. Watermarks are light so the page still reads. */
    fun watermarkColour(strength: String): PdfRgb = when (strength) {
        "medium" -> PdfRgb(0.7f, 0.7f, 0.7f)
        "dark" -> PdfRgb(0.5f, 0.5f, 0.5f)
        else -> PdfRgb(0.85f, 0.85f, 0.85f)
    }

    /** The grey page numbers are drawn in: a dark grey, so they read without drawing the eye. */
    val NUMBER_COLOUR: PdfRgb = PdfRgb(0.25f, 0.25f, 0.25f)

    val POSITIONS: List<String> = listOf("bottom-center", "bottom-left", "bottom-right", "top-center", "top-left", "top-right")

    val STRENGTHS: List<String> = listOf("light", "medium", "dark")

    private val TOKEN = Regex("\\{([a-zA-Z]+)\\}")
}

/**
 * Numbers every page (phase 5.5, FR-PDF-006). Parameters: `format` (text, default `{page}`, may use `{pages}`), `position` (one of
 * [PageStamps.POSITIONS], default bottom-center), `startAt` (the number of the first page, default 1), `size` (points, default 10),
 * and `skipFirst` (true to leave the first page unnumbered, default false).
 *
 * The numbers are drawn in the app's typeface through [editor.editContent], so the file keeps every page's own content.
 */
class PageNumbersStepExecutor(
    private val editor: PdfEditor,
    private val fontBytes: () -> ByteArray?,
) : RecipeStepExecutor {
    override val type: String = TYPE

    override val parameters: List<RecipeParameter> = listOf(
        RecipeParameter("format", RecipeParameterKind.TEXT, default = JsonPrimitive("{page}")),
        RecipeParameter("position", RecipeParameterKind.CHOICE, default = JsonPrimitive("bottom-center"), options = PageStamps.POSITIONS),
        RecipeParameter("startAt", RecipeParameterKind.NUMBER, default = JsonPrimitive(1), min = 1, max = 100_000),
        RecipeParameter("size", RecipeParameterKind.NUMBER, default = JsonPrimitive(10), min = 4, max = 72),
        RecipeParameter("skipFirst", RecipeParameterKind.FLAG, default = JsonPrimitive(false)),
    )

    override fun validate(params: JsonObject): String? {
        params.stringParam("format")?.let { PageStamps.formatProblem(it)?.let { problem -> return problem } }
        if (params["format"] != null && params.stringParam("format") == null) return "format must be text"
        return params.choiceProblem("position", PageStamps.POSITIONS)
            ?: params.rangeProblem("startAt", min = 1, max = 100_000)
            ?: params.rangeProblem("size", min = 4, max = 72)
    }

    override suspend fun run(context: StepContext, params: JsonObject): StepOutcome {
        if (validate(params) != null) return StepOutcome.Failed(REASON_BAD_SETTINGS)
        val format = params.stringParam("format") ?: DEFAULT_FORMAT
        val position = params.stringParam("position") ?: DEFAULT_POSITION
        val startAt = params.intParam("startAt") ?: 1
        val size = params.intParam("size")?.toFloat() ?: DEFAULT_SIZE
        val skipFirst = params.flagParam("skipFirst", default = false)
        val path = context.workFile.absolutePath
        val info = when (val opened = editor.inspect(path, null)) {
            is PdfOpenResult.Opened -> opened.info
            else -> return StepOutcome.Failed(REASON_UNREADABLE)
        }
        val font = fontBytes()?.takeIf { it.isNotEmpty() } ?: return StepOutcome.Failed(REASON_FONT_MISSING)
        val edits = (0 until info.pageCount).filterNot { skipFirst && it == 0 }.map { index ->
            val page = info.pages[index]
            val text = PageStamps.pageNumberText(format, page = startAt + index, pages = info.pageCount)
            val width = PageStamps.estimatedWidth(text, size)
            val (x, y) = PageStamps.numberOrigin(position, page.widthPt, page.heightPt, width, size)
            PdfContentEdit.AddText(
                pageIndex = index,
                text = text,
                fontBytes = font,
                sizePt = size,
                color = PageStamps.NUMBER_COLOUR,
                x = x,
                y = y,
            )
        }
        if (edits.isEmpty()) return StepOutcome.Succeeded()
        return when (val result = editor.editContent(path, null, edits)) {
            is PdfContentResult.Saved -> StepOutcome.Succeeded()
            is PdfContentResult.MissingGlyph -> StepOutcome.Failed(REASON_MISSING_GLYPH)
            is PdfContentResult.Failed -> StepOutcome.Failed(REASON_STAMP_FAILED)
        }
    }

    companion object {
        const val TYPE: String = "page-numbers"
        const val REASON_BAD_SETTINGS = "recipe_stamp_settings"
        const val REASON_UNREADABLE = "recipe_pdf_unreadable"
        const val REASON_FONT_MISSING = "recipe_stamp_font_missing"
        const val REASON_MISSING_GLYPH = "recipe_stamp_missing_glyph"
        const val REASON_STAMP_FAILED = "recipe_stamp_failed"
        const val DEFAULT_FORMAT = "{page}"
        const val DEFAULT_POSITION = "bottom-center"
        const val DEFAULT_SIZE = 10f
    }
}

/**
 * Draws a watermark on every page (phase 5.5, FR-PDF-013). Parameters: `text` (required, up to [MAX_TEXT_LENGTH] characters), `strength`
 * ("light", "medium" or "dark", default light) and `size` (points, 12 to 200, default 64).
 *
 * The watermark is drawn level and centred. A PDF text edit has no rotation, so a diagonal watermark is not offered.
 */
class WatermarkStepExecutor(
    private val editor: PdfEditor,
    private val fontBytes: () -> ByteArray?,
) : RecipeStepExecutor {
    override val type: String = TYPE

    override val parameters: List<RecipeParameter> = listOf(
        RecipeParameter("text", RecipeParameterKind.TEXT, required = true),
        RecipeParameter("strength", RecipeParameterKind.CHOICE, default = JsonPrimitive("light"), options = PageStamps.STRENGTHS),
        RecipeParameter("size", RecipeParameterKind.NUMBER, default = JsonPrimitive(DEFAULT_SIZE.toInt()), min = 12, max = 200),
    )

    override fun validate(params: JsonObject): String? {
        val text = params.stringParam("text") ?: return "text is required"
        if (text.isBlank()) return "text is empty"
        if (text.length > MAX_TEXT_LENGTH) return "text is longer than $MAX_TEXT_LENGTH characters"
        return params.choiceProblem("strength", PageStamps.STRENGTHS)
            ?: params.rangeProblem("size", min = 12, max = 200)
    }

    override suspend fun run(context: StepContext, params: JsonObject): StepOutcome {
        if (validate(params) != null) return StepOutcome.Failed(REASON_BAD_SETTINGS)
        val text = params.stringParam("text") ?: return StepOutcome.Failed(REASON_BAD_SETTINGS)
        val strength = params.stringParam("strength") ?: "light"
        val size = params.intParam("size")?.toFloat() ?: DEFAULT_SIZE
        val path = context.workFile.absolutePath
        val info = when (val opened = editor.inspect(path, null)) {
            is PdfOpenResult.Opened -> opened.info
            else -> return StepOutcome.Failed(PageNumbersStepExecutor.REASON_UNREADABLE)
        }
        val font = fontBytes()?.takeIf { it.isNotEmpty() } ?: return StepOutcome.Failed(PageNumbersStepExecutor.REASON_FONT_MISSING)
        val width = PageStamps.estimatedWidth(text, size)
        val colour = PageStamps.watermarkColour(strength)
        val edits = (0 until info.pageCount).map { index ->
            val page = info.pages[index]
            val (x, y) = PageStamps.watermarkOrigin(page.widthPt, page.heightPt, width, size)
            PdfContentEdit.AddText(pageIndex = index, text = text, fontBytes = font, sizePt = size, color = colour, x = x, y = y)
        }
        if (edits.isEmpty()) return StepOutcome.Succeeded()
        return when (val result = editor.editContent(path, null, edits)) {
            is PdfContentResult.Saved -> StepOutcome.Succeeded()
            is PdfContentResult.MissingGlyph -> StepOutcome.Failed(PageNumbersStepExecutor.REASON_MISSING_GLYPH)
            is PdfContentResult.Failed -> StepOutcome.Failed(PageNumbersStepExecutor.REASON_STAMP_FAILED)
        }
    }

    companion object {
        const val TYPE: String = "watermark"
        const val REASON_BAD_SETTINGS = "recipe_stamp_settings"
        const val MAX_TEXT_LENGTH: Int = 60
        const val DEFAULT_SIZE: Float = 64f
    }
}
