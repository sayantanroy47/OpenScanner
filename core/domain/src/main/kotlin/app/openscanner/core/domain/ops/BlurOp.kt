// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import app.openscanner.core.model.RecipeOpIds
import app.openscanner.engine.imaging.PixelImage
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What the blur brush does to the paper under it (FR-EDT-018). */
enum class BlurMode(val id: String) {
    /** Each block of the picture under the brush becomes the average colour of the covered pixels in it: a mosaic. */
    PIXELATE("pixelate"),

    /** The picture under the brush is softened by a box blur run three times, which closely approximates a Gaussian blur. */
    BLUR("blur"),
    ;

    companion object {
        /** The mode with this [id]; an id this build does not know reads as [PIXELATE], the default. */
        fun fromId(id: String): BlurMode = entries.firstOrNull { it.id == id } ?: PIXELATE
    }
}

/**
 * Pixelates or blurs what the person rubbed over with the blur brush (FR-EDT-018).
 *
 * The strokes are stored in the recipe as vector paths ([BrushPaths], the same text the eraser keeps), so the effect stays
 * editable: changing the mode, the strength or the strokes re-renders from the original. Only the covered pixels change; the
 * rest of the page is copied as it was.
 *
 * The mode and the strength belong to the whole operation, so they apply to every stroke on the page. The operation runs
 * [OpStage.LATE]: the strokes were drawn on the finished picture, so they are applied to it.
 */
class BlurOp : RecipeOpHandler {
    override val schema: OpSchema = SCHEMA

    override val engineVersion: String = ENGINE_VERSION

    override val stage: OpStage = OpStage.LATE

    override fun apply(image: PixelImage, parameters: OpParameters, context: OpContext): PixelImage {
        val strokes = BrushPaths.decode(parameters.text(PATHS))
        val mask = BrushMask.paint(strokes, image.width, image.height) ?: return image
        val strength = parameters.float(STRENGTH)
        val out = image.copy()
        when (BlurMode.fromId(parameters.choice(MODE))) {
            BlurMode.PIXELATE -> pixelate(image, out, mask, pixelateBlock(image.width, strength))
            BlurMode.BLUR -> blur(image, out, mask, blurRadius(image.width, strength))
        }
        return out
    }

    /**
     * Every block of [block] by [block] pixels (aligned to the picture's top left, the last row and column may be shorter)
     * becomes the average of its covered pixels, and only those pixels change. A block with no covered pixel is left alone.
     */
    internal fun pixelate(source: PixelImage, out: PixelImage, mask: BooleanArray, block: Int) {
        val w = source.width
        val h = source.height
        for (by in 0 until h step block) {
            for (bx in 0 until w step block) {
                val yEnd = min(h, by + block)
                val xEnd = min(w, bx + block)
                var red = 0L
                var green = 0L
                var blue = 0L
                var count = 0L
                for (y in by until yEnd) {
                    for (x in bx until xEnd) {
                        if (!mask[y * w + x]) continue
                        red += source.red(x, y)
                        green += source.green(x, y)
                        blue += source.blue(x, y)
                        count++
                    }
                }
                if (count == 0L) continue
                val r = (red / count).toInt()
                val g = (green / count).toInt()
                val b = (blue / count).toInt()
                for (y in by until yEnd) {
                    for (x in bx until xEnd) {
                        if (mask[y * w + x]) out.set(x, y, r, g, b)
                    }
                }
            }
        }
    }

    /**
     * The covered pixels are replaced by the picture blurred with a box of [radius] pixels, run [BLUR_PASSES] times. Each pass
     * reads [radius] pixels beyond the one before it, so the box read is widened by that much per pass. A covered pixel then
     * sees exactly the neighbours it would see in a blur of the whole picture, and the work is only as large as the strokes.
     */
    internal fun blur(source: PixelImage, out: PixelImage, mask: BooleanArray, radius: Int) {
        val w = source.width
        val h = source.height
        val box = BrushMask.bounds(mask, w, h) ?: return
        val margin = radius * BLUR_PASSES
        val x0 = max(0, box[0] - margin)
        val y0 = max(0, box[1] - margin)
        val x1 = min(w - 1, box[2] + margin)
        val y1 = min(h - 1, box[3] + margin)
        val bw = x1 - x0 + 1
        val bh = y1 - y0 + 1
        val planes = Array(PixelImage.CHANNELS) { channel ->
            var plane = FloatArray(bw * bh) { i ->
                channelOf(source, x0 + i % bw, y0 + i / bw, channel).toFloat()
            }
            repeat(BLUR_PASSES) { plane = PagePixels.boxBlur(plane, bw, bh, radius) }
            plane
        }
        for (y in box[1]..box[3]) {
            for (x in box[0]..box[2]) {
                if (!mask[y * w + x]) continue
                val at = (y - y0) * bw + (x - x0)
                out.set(x, y, round(planes[0][at]), round(planes[1][at]), round(planes[2][at]))
            }
        }
    }

    private fun channelOf(image: PixelImage, x: Int, y: Int, channel: Int): Int = when (channel) {
        0 -> image.red(x, y)
        1 -> image.green(x, y)
        else -> image.blue(x, y)
    }

    private fun round(value: Float): Int = (value + HALF).toInt().coerceIn(0, MAX_CHANNEL)

    companion object {
        const val ID = RecipeOpIds.BLUR

        /** The mode, one of [BlurMode]'s ids. */
        const val MODE = "mode"

        /** 0 to 1: how coarse the pixelation is, or how far the blur reaches. */
        const val STRENGTH = "strength"

        /** The strokes, as [BrushPaths] writes them; the same key the eraser's operation uses. */
        const val PATHS = "paths"

        const val ENGINE_VERSION = "blur-box3-1"

        const val DEFAULT_STRENGTH = 0.5f
        const val MIN_STRENGTH = 0f
        const val MAX_STRENGTH = 1f

        /** Block size, as a share of the picture's width, at full strength. */
        private const val PIXELATE_SHARE = 0.02f

        /** Blur reach, as a share of the picture's width, at full strength. */
        private const val BLUR_SHARE = 0.01f
        private const val MIN_BLOCK = 2
        private const val MIN_RADIUS = 1
        private const val BLUR_PASSES = 3
        private const val HALF = 0.5f
        private const val MAX_CHANNEL = 255

        val SCHEMA = OpSchema(
            ID,
            version = 1,
            params = listOf(
                OpParam.ChoiceParam(MODE, BlurMode.entries.map { it.id }, BlurMode.PIXELATE.id),
                OpParam.FloatParam(STRENGTH, DEFAULT_STRENGTH, MIN_STRENGTH, MAX_STRENGTH),
                OpParam.TextParam(PATHS, BrushPaths.MAX_LENGTH, BrushPaths.ALLOWED),
            ),
        )

        /** The side of a pixelation block for a picture [width] pixels wide: at least two pixels, growing with [strength]. */
        internal fun pixelateBlock(width: Int, strength: Float): Int =
            max(MIN_BLOCK, (width * strength * PIXELATE_SHARE).roundToInt())

        /** The reach of the blur, in pixels, for a picture [width] pixels wide: at least one pixel, growing with [strength]. */
        internal fun blurRadius(width: Int, strength: Float): Int =
            MIN_RADIUS + (width * strength * BLUR_SHARE).roundToInt()
    }
}
