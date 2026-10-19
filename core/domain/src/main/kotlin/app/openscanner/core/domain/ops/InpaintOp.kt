// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import app.openscanner.core.model.RecipeOpIds
import app.openscanner.engine.imaging.PixelImage
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * One stroke of the eraser brush: a path through the picture, and how wide the brush was (M1 1.19-01).
 *
 * Positions are in thousandths of the picture's width and height, and the radius is in thousandths of its width, so a stroke
 * means the same on the small picture the editor shows and the big one the render works on.
 */
class BrushStroke(val radius: Int, val points: List<Pair<Int, Int>>)

/**
 * The text a recipe keeps for the eraser: strokes as vector paths, not as a bitmap, so a recipe stays small and a stroke can be
 * undone by name (M1 1.19-01).
 *
 * `radius:x,y x,y x,y;radius:x,y ...`: strokes separated by `;`, a radius then a colon then points separated by spaces.
 */
object BrushPaths {
    const val MAX_LENGTH = 24_000
    val ALLOWED = Regex("^[0-9:, ;]*$")

    fun encode(strokes: List<BrushStroke>): String =
        strokes.joinToString(";") { stroke ->
            "${stroke.radius}:" + stroke.points.joinToString(" ") { "${it.first},${it.second}" }
        }

    /** The strokes in [text]; one that does not read is dropped, never half read. */
    fun decode(text: String): List<BrushStroke> {
        if (text.isBlank() || text.length > MAX_LENGTH) return emptyList()
        return text.split(';').mapNotNull { part ->
            val halves = part.split(':')
            if (halves.size != 2) return@mapNotNull null
            val radius = halves[0].trim().toIntOrNull()?.takeIf { it in 1..MAX_RADIUS } ?: return@mapNotNull null
            val points = halves[1].trim().split(' ').filter { it.isNotEmpty() }.map { pair ->
                val xy = pair.split(',')
                val x = xy.getOrNull(0)?.toIntOrNull()
                val y = xy.getOrNull(1)?.toIntOrNull()
                if (xy.size != 2 || x == null || y == null) return@mapNotNull null
                x.coerceIn(0, THOUSAND) to y.coerceIn(0, THOUSAND)
            }
            if (points.isEmpty()) null else BrushStroke(radius, points)
        }
    }

    /**
     * The strokes as they land on the picture after it is turned [degrees] clockwise (a multiple of 90), so what was rubbed
     * out stays rubbed out where it was on the page (M1 1.19-02). [aspect] is the picture's width over its height before the
     * turn: a radius is measured against the width, which a quarter turn swaps for the height.
     */
    fun turned(strokes: List<BrushStroke>, degrees: Int, aspect: Float): List<BrushStroke> {
        val quarters = ((degrees / QUARTER) % 4 + 4) % 4
        if (quarters == 0) return strokes
        val radiusScale = if (quarters % 2 == 1 && aspect > 0f) aspect else 1f
        return strokes.map { stroke ->
            val points = stroke.points.map { (x, y) ->
                when (quarters) {
                    1 -> THOUSAND - y to x
                    2 -> THOUSAND - x to THOUSAND - y
                    else -> y to THOUSAND - x
                }
            }
            BrushStroke((stroke.radius * radiusScale).toInt().coerceIn(1, MAX_RADIUS), points)
        }
    }

    const val THOUSAND = 1000
    const val MAX_RADIUS = 200
    private const val QUARTER = 90
}

/**
 * Paints out whatever the person rubbed over with the eraser, from the paper around it (M1 1.19-01, FR-EDT-020).
 *
 * The strokes are stored in the recipe as vector paths ([BrushPaths]) and drawn here as discs along each path; the pixels they
 * cover are filled by push-pull interpolation from the pixels around them ([PushPullFill]), so a stain, a signature or a
 * coffee ring becomes paper and the tone of the paper carries across. Nothing outside the strokes changes.
 */
class InpaintOp : RecipeOpHandler {
    override val schema: OpSchema = SCHEMA

    override val engineVersion: String = ENGINE_VERSION

    // The strokes were drawn on the finished picture, so they are applied to it: after the turn, the filter and the sheet.
    override val stage: OpStage = OpStage.LATE

    override fun apply(image: PixelImage, parameters: OpParameters, context: OpContext): PixelImage {
        val strokes = BrushPaths.decode(parameters.text(PATHS))
        if (strokes.isEmpty()) return image
        val w = image.width
        val h = image.height
        val mask = BooleanArray(w * h)
        var any = false
        for (stroke in strokes) {
            val radius = max(1f, stroke.radius * w / BrushPaths.THOUSAND.toFloat())
            val points = stroke.points.map { (x, y) ->
                x * (w - 1) / BrushPaths.THOUSAND.toFloat() to y * (h - 1) / BrushPaths.THOUSAND.toFloat()
            }
            for (i in points.indices) {
                val (ax, ay) = points[i]
                val (bx, by) = points.getOrElse(i + 1) { points[i] }
                val length = hypot(bx - ax, by - ay)
                val steps = max(1, (length / max(1f, radius / 2f)).toInt())
                for (s in 0..steps) {
                    val t = s.toFloat() / steps
                    any = stamp(mask, w, h, ax + (bx - ax) * t, ay + (by - ay) * t, radius) || any
                }
            }
        }
        if (!any) return image
        return PushPullFill.fill(image, mask)
    }

    private fun stamp(mask: BooleanArray, w: Int, h: Int, cx: Float, cy: Float, radius: Float): Boolean {
        var any = false
        val x0 = max(0, (cx - radius).toInt())
        val x1 = min(w - 1, (cx + radius).toInt() + 1)
        val y0 = max(0, (cy - radius).toInt())
        val y1 = min(h - 1, (cy + radius).toInt() + 1)
        val r2 = radius * radius
        for (y in y0..y1) {
            for (x in x0..x1) {
                val dx = x - cx
                val dy = y - cy
                if (dx * dx + dy * dy <= r2) {
                    mask[y * w + x] = true
                    any = true
                }
            }
        }
        return any
    }

    companion object {
        const val ID = RecipeOpIds.INPAINT
        const val PATHS = "paths"
        const val ENGINE_VERSION = "inpaint-pushpull-1"

        val SCHEMA = OpSchema(
            ID,
            version = 1,
            params = listOf(OpParam.TextParam(PATHS, BrushPaths.MAX_LENGTH, BrushPaths.ALLOWED)),
        )
    }
}
