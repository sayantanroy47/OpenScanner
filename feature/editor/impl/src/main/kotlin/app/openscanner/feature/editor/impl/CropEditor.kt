// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Where the image sits inside the crop editor, and how to get back.
 *
 * A crop editor's hardest part is not drawing the quad, it is the inverse mapping: a finger lands in
 * screen pixels, the quad is stored in image-relative fractions, and a scale factor and a letterbox
 * offset sit between them. Getting that wrong produces the classic bug where a handle does not follow
 * the finger near the edges, so the maths lives here - away from Compose - and is tested on its own.
 */
data class CropViewport(
    /** Where the image's top-left corner is drawn, within the editor's box. */
    val originX: Float,
    val originY: Float,
    /** The size the image is drawn at. */
    val width: Float,
    val height: Float,
) {
    /** The quad's point in screen coordinates. */
    fun toScreen(point: Point): Offset =
        Offset(originX + point.x * width, originY + point.y * height)

    /** A screen position as a fraction of the image, clamped to it. */
    fun toImage(offset: Offset): Point = Point(
        x = ((offset.x - originX) / width).coerceIn(0f, 1f),
        y = ((offset.y - originY) / height).coerceIn(0f, 1f),
    )

    /** The on-screen distance that corresponds to [fraction] of the image's shorter side. */
    fun handleRadius(fraction: Float): Float = min(width, height) * fraction

    companion object {
        /**
         * Fits an image of [imageWidth] x [imageHeight] inside [box], centred.
         *
         * `ContentScale.Fit` semantics: the whole image is visible, letterboxed if the aspect ratios
         * differ. The editor must show the whole frame, because a page cropped by the frame is a real
         * case and a user cannot see what they are cutting if the frame is clipped.
         */
        fun fit(box: Size, imageWidth: Int, imageHeight: Int, paddingPx: Float = 0f): CropViewport {
            if (imageWidth <= 0 || imageHeight <= 0 || box.width <= 0f || box.height <= 0f) {
                return CropViewport(0f, 0f, max(1f, box.width), max(1f, box.height))
            }
            val availableWidth = (box.width - paddingPx * 2).coerceAtLeast(1f)
            val availableHeight = (box.height - paddingPx * 2).coerceAtLeast(1f)
            val scale = min(availableWidth / imageWidth, availableHeight / imageHeight)
            val drawnWidth = imageWidth * scale
            val drawnHeight = imageHeight * scale
            return CropViewport(
                originX = (box.width - drawnWidth) / 2f,
                originY = (box.height - drawnHeight) / 2f,
                width = drawnWidth,
                height = drawnHeight,
            )
        }
    }
}

/** Which part of the quad a drag is moving. */
enum class CropHandle {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_RIGHT,
    BOTTOM_LEFT,

    /** The whole quad moves together. */
    BODY,
    NONE,
}

/**
 * The crop editor's interaction rules.
 *
 * Kept as functions rather than as state inside the composable so the rules can be tested without a
 * UI: which handle a touch grabs, and what a drag does to the quad. Both have edge cases a user
 * notices immediately - two corners closer together than a fingertip, a corner dragged past its
 * neighbour and turning the quad inside out - and both are cheap to get right here.
 */
object CropEditor {
    /**
     * The handle a touch at [position] grabs.
     *
     * Nearest wins, and a touch further than [grabRadiusPx] from every corner and from the quad's
     * interior is [CropHandle.NONE] rather than a grab: a stray tap must not move the crop.
     */
    fun handleAt(
        quad: Quad,
        position: Offset,
        viewport: CropViewport,
        grabRadiusPx: Float,
    ): CropHandle {
        val corners = listOf(
            CropHandle.TOP_LEFT to quad.topLeft,
            CropHandle.TOP_RIGHT to quad.topRight,
            CropHandle.BOTTOM_RIGHT to quad.bottomRight,
            CropHandle.BOTTOM_LEFT to quad.bottomLeft,
        )
        var best: CropHandle = CropHandle.NONE
        var bestDistance = grabRadiusPx
        corners.forEach { (handle, point) ->
            val distance = distance(viewport.toScreen(point), position)
            if (distance <= bestDistance) {
                bestDistance = distance
                best = handle
            }
        }
        if (best != CropHandle.NONE) return best

        // No corner was close enough: a touch inside the quad moves the whole crop, which is how a
        // user nudges a good detection rather than redoing it.
        return if (isInside(quad, viewport.toImage(position))) CropHandle.BODY else CropHandle.NONE
    }

    /**
     * Moves one corner to [to], keeping the quad convex.
     *
     * Convexity is enforced rather than repaired: a concave "quad" is not a page, the warp's
     * homography is undefined for it, and letting a user produce one would turn a slip into a corrupt
     * render. A move that would do it is refused, which reads to the user as the handle sticking.
     */
    fun moveCorner(quad: Quad, handle: CropHandle, to: Point): Quad {
        val point = Point(to.x.coerceIn(0f, 1f), to.y.coerceIn(0f, 1f))
        val moved = when (handle) {
            CropHandle.TOP_LEFT -> quad.copy(topLeft = point)
            CropHandle.TOP_RIGHT -> quad.copy(topRight = point)
            CropHandle.BOTTOM_RIGHT -> quad.copy(bottomRight = point)
            CropHandle.BOTTOM_LEFT -> quad.copy(bottomLeft = point)
            else -> return quad
        }
        return if (moved.isConvex()) moved else quad
    }

    /**
     * Translates the whole quad by a drag delta, staying inside the frame.
     *
     * The clamp is uniform: if any corner would leave the frame the whole quad is held, so a drag can
     * never squash the crop against an edge.
     */
    fun moveBody(quad: Quad, deltaX: Float, deltaY: Float): Quad {
        val points = quad.points
        val minX = points.minOf { it.x }
        val maxX = points.maxOf { it.x }
        val minY = points.minOf { it.y }
        val maxY = points.maxOf { it.y }
        val clampedX = deltaX.coerceIn(-minX, 1f - maxX)
        val clampedY = deltaY.coerceIn(-minY, 1f - maxY)
        if (clampedX == 0f && clampedY == 0f) return quad
        return quad.translated(clampedX, clampedY)
    }

    /** True when [point] is inside the quad, by the same-side-of-every-edge test. */
    fun isInside(quad: Quad, point: Point): Boolean {
        val points = quad.points
        var sign = 0
        for (index in points.indices) {
            val a = points[index]
            val b = points[(index + 1) % points.size]
            val cross = (b.x - a.x) * (point.y - a.y) - (b.y - a.y) * (point.x - a.x)
            if (abs(cross) < 1e-4f) continue
            val current = if (cross > 0f) 1 else -1
            if (sign == 0) {
                sign = current
            } else if (sign != current) {
                return false
            }
        }
        return sign != 0
    }

    /**
     * Grows a quad outwards by [fraction] of the image, for the "detected slightly too tight" case
     * (FR-CAP-004's edge adjustment).
     */
    fun expand(quad: Quad, fraction: Float): Quad {
        val centreX = quad.points.map { it.x }.average().toFloat()
        val centreY = quad.points.map { it.y }.average().toFloat()
        fun grow(point: Point) = Point(
            x = (centreX + (point.x - centreX) * (1f + fraction)).coerceIn(0f, 1f),
            y = (centreY + (point.y - centreY) * (1f + fraction)).coerceIn(0f, 1f),
        )
        return Quad(
            grow(quad.topLeft),
            grow(quad.topRight),
            grow(quad.bottomRight),
            grow(quad.bottomLeft),
        )
    }

    private fun distance(first: Offset, second: Offset): Float =
        hypot(first.x - second.x, first.y - second.y)
}

/** Shifts every corner. */
internal fun Quad.translated(dx: Float, dy: Float): Quad = Quad(
    topLeft = Point(topLeft.x + dx, topLeft.y + dy),
    topRight = Point(topRight.x + dx, topRight.y + dy),
    bottomRight = Point(bottomRight.x + dx, bottomRight.y + dy),
    bottomLeft = Point(bottomLeft.x + dx, bottomLeft.y + dy),
)

/** True when every corner turns the same way, which is what makes a quad warpable. */
internal fun Quad.isConvex(): Boolean {
    val points = points
    var sign = 0
    for (index in points.indices) {
        val a = points[index]
        val b = points[(index + 1) % points.size]
        val c = points[(index + 2) % points.size]
        val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
        if (abs(cross) < 1e-3f) continue
        val current = if (cross > 0f) 1 else -1
        if (sign == 0) {
            sign = current
        } else if (sign != current) {
            return false
        }
    }
    return true
}
