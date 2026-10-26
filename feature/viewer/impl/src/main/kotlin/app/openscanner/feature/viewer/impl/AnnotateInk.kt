// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.PdfPoint
import java.util.Collections
import kotlin.math.hypot

/**
 * One freehand stroke as it is drawn (M3 3.3, FR-ANN-002): the points the pen passed through, and the pressure at each.
 *
 * A point closer than [MIN_STEP] points to the last one is not kept, so a slow pen does not store thousands of points that
 * draw the same line. The stroke is stored as one ink annotation; its pressure sets the width it is stored with.
 */
internal class InkStroke {
    private val points = ArrayList<PdfPoint>()
    private val pressures = ArrayList<Float>()

    val size: Int get() = points.size

    /** Adds a point, unless it is too close to the last one. True when it was kept. */
    fun add(point: PdfPoint, pressure: Float): Boolean {
        val last = points.lastOrNull()
        if (last != null && hypot(point.x - last.x, point.y - last.y) < MIN_STEP) return false
        points += point
        pressures += pressure.coerceIn(0f, 1f)
        return true
    }

    /**
     * The points, in the order the pen passed them. A live view rather than a copy: a drag asks for the points after every move, and a
     * copy of the whole stroke each time grows with the stroke. The view grows as the stroke does, so a caller that keeps the points
     * past the next move takes its own copy.
     */
    fun points(): List<PdfPoint> = Collections.unmodifiableList(points)

    /** The average pressure of the stroke, or 1 for a stroke with no pressure recorded (a finger or a mouse). */
    fun meanPressure(): Float = if (pressures.isEmpty()) 1f else pressures.average().toFloat()

    companion object {
        /** The least distance between two kept points, in points on the page. */
        const val MIN_STEP: Float = 0.6f
    }
}

/**
 * The width a stroke is stored with (M3 3.3, FR-ANN-002: stylus pressure). A stylus is drawn lighter at a light touch and
 * heavier at a firm one; a finger or a mouse always draws at the chosen width. The result is kept within half to one and a
 * half times the chosen width.
 */
internal fun penWidth(chosen: Float, pressure: Float, stylus: Boolean): Float {
    if (!stylus) return chosen
    val factor = (0.4f + 1.2f * pressure.coerceIn(0f, 1f)).coerceIn(0.5f, 1.5f)
    return chosen * factor
}
