// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ocr

import app.openscanner.core.common.OsLog
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.domain.imaging.RenderPipeline
import app.openscanner.core.domain.imaging.StepInput
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Page
import app.openscanner.core.model.Recipe
import java.io.File
import kotlin.math.abs

/**
 * The picture text recognition reads, when it should not be the page's render (R4 OCRSRC).
 *
 * The reader reads the render, which is right for every look but one: Black & White is a hard threshold, and the threshold
 * destroys thin strokes and small print before the reader sees them. On 38 photographed pages (R4 O1, DocUNet) the same page read
 * at 19.5 % character error in B&W against 7.8 % as photographed (Gray 8.3 %, Magic Color 8.2 %). Scanner apps read the tone
 * picture and only show the bilevel one, and so does this: a page whose render is bilevel is read from the same page drawn
 * without its look.
 *
 * The words' boxes are fractions of the page ([app.openscanner.engine.ocr.OcrWord.corners]), and the picture read here is drawn by
 * the same steps as the render (crop, warp, turn, tilt, clean-up, paper) with only the look left out, so its boxes are the
 * render's boxes, at whatever pixel size it has.
 */
fun interface OcrReadingPicture {
    /**
     * The JPEG bytes the reader should read for [page], whose render is [render]; null to read the render itself (the look keeps
     * the text, or the picture could not be drawn).
     */
    suspend fun bytesFor(page: Page, render: File): ByteArray?
}

/** Which looks the reader must not read, and the recipe it reads instead. */
object OcrReadingLook {
    /**
     * True when the render of a page with [filter] is a bilevel picture: Black & White, Auto when it chose Black & White
     * ([autoChoice], the concrete look Auto picked, kept beside the render), and any look's 1-bit variant. Every other look measured
     * within 0.5 points of the plain photo's character error (R4 O1-010, F1), so it keeps the render.
     */
    fun destroysText(filter: FilterRef, autoChoice: String?): Boolean {
        if (filter.oneBit) return true
        val concrete = if (filter.id == FilterIds.AUTO) autoChoice?.trim() else filter.id
        return concrete == FilterIds.BLACK_AND_WHITE
    }

    /**
     * [recipe] without its look: the page as photographed, through the same crop, turn, tilt, clean-up and paper. Of the tones
     * measured this read best (7.8 % against Gray 8.3 % and Magic Color 8.2 %), and it costs no filter pass. The sliders go too:
     * on a B&W page they were set for the threshold.
     */
    fun readingRecipe(recipe: Recipe): Recipe = recipe.copy(filter = FilterRef(id = FilterIds.ORIGINAL), adjust = Adjustments())

    /** The file beside a render where the look Auto chose is kept (PageRenderer writes it). */
    fun autoChoiceFile(render: File): File = File(render.parentFile, render.name + ".auto")
}

/**
 * [OcrReadingPicture] drawn by the render pipeline, in memory: nothing is written or cached, so no second picture of the page is
 * kept on disk. The picture is drawn at the render's own resolution (the reader then decodes it at its own size, as it does the
 * render), under the pipeline's bound on renders at once, and dropped when the reader is done.
 *
 * A picture that cannot be trusted to have the render's geometry is not used: a step failed while drawing it, or its shape differs
 * from the render's by more than a pixel's rounding. The render is read then, as before.
 */
class ToneReadingPicture(
    private val pipeline: RenderPipeline,
    /** A picture's upright width and height from its header; null when unknown. */
    private val sizeOf: (String) -> Pair<Int, Int>? = UprightBitmap::sizeOf,
) : OcrReadingPicture {
    override suspend fun bytesFor(page: Page, render: File): ByteArray? {
        val autoChoice = page.recipe.filter.takeIf { it.id == FilterIds.AUTO }?.let {
            runCatching { OcrReadingLook.autoChoiceFile(render).takeIf(File::isFile)?.readText() }.getOrNull()
        }
        if (!OcrReadingLook.destroysText(page.recipe.filter, autoChoice)) return null
        val original = File(page.originalPath)
        val bytes = runCatching { original.readBytes() }.getOrNull() ?: return null
        val output = try {
            pipeline.run(StepInput(bytes, page, OcrReadingLook.readingRecipe(page.recipe)))
        } catch (_: OutOfMemoryError) {
            OsLog.w("Ocr", "tone picture too large; reading the render")
            return null
        }
        if (output.failedSteps.isNotEmpty()) {
            OsLog.w("Ocr", "tone picture lost ${output.failedSteps}; reading the render")
            return null
        }
        val jpeg = output.jpeg
        val drawn = if (output.widthPx > 0 && output.heightPx > 0) {
            output.widthPx to output.heightPx
        } else if (jpeg === bytes) {
            sizeOf(original.absolutePath)
        } else {
            null
        }
        val rendered = sizeOf(render.absolutePath)
        if (drawn != null && rendered != null && !sameShape(drawn, rendered)) {
            OsLog.w("Ocr", "tone picture ${drawn.first}x${drawn.second} is not the render's shape; reading the render")
            return null
        }
        return jpeg
    }

    /** True when two sizes are the same picture at some scale: the aspect ratios agree to within a pixel of the shorter side. */
    private fun sameShape(a: Pair<Int, Int>, b: Pair<Int, Int>): Boolean {
        if (a.first <= 0 || a.second <= 0 || b.first <= 0 || b.second <= 0) return true
        val ratioA = a.first.toDouble() / a.second
        val ratioB = b.first.toDouble() / b.second
        val tolerance = 1.0 / minOf(a.first, a.second, b.first, b.second) + SHAPE_SLACK
        return abs(ratioA - ratioB) / ratioB <= tolerance
    }

    private companion object {
        /** On top of a pixel's rounding: a JPEG's sides are whole pixels, and a warp may round its size either way. */
        const val SHAPE_SLACK = 0.005
    }
}
