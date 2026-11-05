// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** A point in a picture's own pixels (or, once mapped, in fractions of it). */
internal data class Pt(val x: Float, val y: Float)

/**
 * A rectangle at any angle: where a line of text is.
 *
 * [u] is the unit vector along the text (its "width" direction) and [v] the one across it, pointing down the page, so
 * the corners are always in the order a reader expects - top-left, top-right, bottom-right, bottom-left of the text
 * itself - however the page is turned.
 */
internal class OrientedRect(
    val center: Pt,
    val u: Pt,
    val v: Pt,
    /** Half the length along the text. */
    val halfLength: Float,
    /** Half the height across the text. */
    val halfHeight: Float,
) {
    val length: Float get() = halfLength * 2f
    val height: Float get() = halfHeight * 2f

    fun corner(along: Float, across: Float): Pt = Pt(
        center.x + u.x * halfLength * along + v.x * halfHeight * across,
        center.y + u.y * halfLength * along + v.y * halfHeight * across,
    )

    /** Top-left, top-right, bottom-right, bottom-left. */
    fun corners(): List<Pt> = listOf(corner(-1f, -1f), corner(1f, -1f), corner(1f, 1f), corner(-1f, 1f))

    /** The same rectangle grown by [by] on every side, which is what DB's "unclip" does to a text box. */
    fun grown(by: Float) = OrientedRect(center, u, v, halfLength + by, halfHeight + by)

    /**
     * The same rectangle read the other way: [u] and [v] both turned through 180 degrees, so the line is read from its other
     * end, the strip comes out upside down, and the corners still run top-left, top-right, bottom-right, bottom-left of the text
     * as it is then read.
     */
    fun reversed() = OrientedRect(center, Pt(-u.x, -u.y), Pt(-v.x, -v.y), halfLength, halfHeight)

    /** True when [x], [y] lies inside. */
    fun contains(x: Float, y: Float): Boolean {
        val dx = x - center.x
        val dy = y - center.y
        return abs(dx * u.x + dy * u.y) <= halfLength && abs(dx * v.x + dy * v.y) <= halfHeight
    }
}

/** Convex hull and the smallest rectangle round it: the geometry DB post-processing needs, without OpenCV. */
internal object Hulls {
    /** The convex hull of [points] (Andrew's monotone chain), counter-clockwise in a y-up frame. */
    fun convexHull(points: List<Pt>): List<Pt> {
        if (points.size < 3) return points
        val sorted = points.sortedWith(compareBy<Pt> { it.x }.thenBy { it.y })
        fun cross(o: Pt, a: Pt, b: Pt) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
        val lower = ArrayList<Pt>()
        for (p in sorted) {
            while (lower.size >= 2 &&
                cross(lower[lower.size - 2], lower.last(), p) <= 0f
            ) {
                lower.removeAt(lower.size - 1)
            }
            lower.add(p)
        }
        val upper = ArrayList<Pt>()
        for (p in sorted.asReversed()) {
            while (upper.size >= 2 &&
                cross(upper[upper.size - 2], upper.last(), p) <= 0f
            ) {
                upper.removeAt(upper.size - 1)
            }
            upper.add(p)
        }
        lower.removeAt(lower.size - 1)
        upper.removeAt(upper.size - 1)
        return lower + upper
    }

    /**
     * The smallest-area rectangle containing [points], found by trying each hull edge as one side: the optimum always
     * has a side flush with an edge (the rotating-calipers result). The longer side becomes the text's direction and the
     * direction is turned to point rightwards, so a line is read the way it is written.
     */
    fun minAreaRect(points: List<Pt>): OrientedRect? {
        val hull = convexHull(points)
        if (hull.isEmpty()) return null
        if (hull.size < 3) {
            val p = hull.first()
            return OrientedRect(p, Pt(1f, 0f), Pt(0f, 1f), 0.5f, 0.5f)
        }
        var best: OrientedRect? = null
        var bestArea = Float.MAX_VALUE
        for (i in hull.indices) {
            val a = hull[i]
            val b = hull[(i + 1) % hull.size]
            val length = hypot(b.x - a.x, b.y - a.y)
            if (length < EPSILON) continue
            val ux = (b.x - a.x) / length
            val uy = (b.y - a.y) / length
            var minU = Float.MAX_VALUE
            var maxU = -Float.MAX_VALUE
            var minV = Float.MAX_VALUE
            var maxV = -Float.MAX_VALUE
            for (p in hull) {
                val pu = p.x * ux + p.y * uy
                val pv = -p.x * uy + p.y * ux
                if (pu < minU) minU = pu
                if (pu > maxU) maxU = pu
                if (pv < minV) minV = pv
                if (pv > maxV) maxV = pv
            }
            val area = (maxU - minU) * (maxV - minV)
            if (area < bestArea) {
                bestArea = area
                val cu = (minU + maxU) / 2f
                val cv = (minV + maxV) / 2f
                best = oriented(
                    center = Pt(cu * ux - cv * uy, cu * uy + cv * ux),
                    ux = ux, uy = uy,
                    halfU = (maxU - minU) / 2f,
                    halfV = (maxV - minV) / 2f,
                )
            }
        }
        return best
    }

    /**
     * Makes the longer side the text's direction, rightwards, with the cross direction pointing down.
     *
     * The direction chosen here is only a first guess (`dx >= 0`). The pipeline then makes every line of a page run the same way
     * ([LineDirection.aligned]) and turns the whole page's lines round when the recogniser reads them better that way (A3-001,
     * round 3): a page upside down or on its side is read as the right way up. A single line printed upside down inside an upright
     * page is still read the page's way (A3-013): a per-line orientation model costs time on every line, for a rare case.
     */
    private fun oriented(center: Pt, ux: Float, uy: Float, halfU: Float, halfV: Float): OrientedRect {
        var dx = ux
        var dy = uy
        var halfLength = halfU
        var halfHeight = halfV
        if (halfV > halfU) {
            // The long side is the other one.
            dx = -uy
            dy = ux
            halfLength = halfV
            halfHeight = halfU
        }
        if (dx < 0f || (dx == 0f && dy < 0f)) {
            dx = -dx
            dy = -dy
        }
        // v is u turned a quarter clockwise on screen (y grows downward), so it points down for a rightward u.
        return OrientedRect(center, Pt(dx, dy), Pt(-dy, dx), halfLength, halfHeight)
    }

    fun perimeter(rect: OrientedRect): Float = 2f * (rect.length + rect.height)

    fun area(rect: OrientedRect): Float = rect.length * rect.height

    private const val EPSILON = 1e-6f

    @Suppress("unused")
    private fun norm(x: Float, y: Float) = sqrt(x * x + y * y)
}
