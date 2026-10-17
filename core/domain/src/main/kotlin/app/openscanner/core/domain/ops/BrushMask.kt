// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The pixels a set of brush strokes covers, as one flag per pixel (FR-EDT-018).
 *
 * Each stroke is a row of discs along its path, the same discs the eraser paints ([InpaintOp]), so the blur brush covers
 * exactly the pixels the eraser would have. Positions are in thousandths of the picture, as [BrushPaths] stores them.
 */
internal object BrushMask {
    /** The covered pixels of a [width] by [height] picture, or null when no stroke reaches a pixel of it. */
    fun paint(strokes: List<BrushStroke>, width: Int, height: Int): BooleanArray? {
        val mask = BooleanArray(width * height)
        var any = false
        for (stroke in strokes) {
            val radius = max(1f, stroke.radius * width / BrushPaths.THOUSAND.toFloat())
            val points = stroke.points.map { (x, y) ->
                x * (width - 1) / BrushPaths.THOUSAND.toFloat() to y * (height - 1) / BrushPaths.THOUSAND.toFloat()
            }
            for (i in points.indices) {
                val (ax, ay) = points[i]
                val (bx, by) = points.getOrElse(i + 1) { points[i] }
                val length = hypot(bx - ax, by - ay)
                val steps = max(1, (length / max(1f, radius / 2f)).toInt())
                for (s in 0..steps) {
                    val t = s.toFloat() / steps
                    any = disc(mask, width, height, ax + (bx - ax) * t, ay + (by - ay) * t, radius) || any
                }
            }
        }
        return if (any) mask else null
    }

    /** The smallest box that holds every covered pixel, as `[left, top, right, bottom]`, inclusive. Empty mask: null. */
    fun bounds(mask: BooleanArray, width: Int, height: Int): IntArray? {
        var left = width
        var top = height
        var right = -1
        var bottom = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (!mask[y * width + x]) continue
                left = min(left, x)
                top = min(top, y)
                right = max(right, x)
                bottom = max(bottom, y)
            }
        }
        return if (right < 0) null else intArrayOf(left, top, right, bottom)
    }

    private fun disc(mask: BooleanArray, w: Int, h: Int, cx: Float, cy: Float, radius: Float): Boolean {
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
}
