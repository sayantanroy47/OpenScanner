// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.engine.ocr.ReadingOrder
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Which way a page's lines run, and the page's lines put in the frame of their own text (A3-001, round 3).
 *
 * The detector finds a line's box but not which end the line starts at: a box is a rectangle, and the same rectangle holds a
 * line read left to right and the same line turned upside down. [Hulls.minAreaRect] guesses "rightwards", which is right for an
 * upright page and wrong for one that reached the recogniser upside down or on its side. The guess was also made line by line, so
 * on a page turned a quarter (its lines nearly vertical) the lines could be guessed different ways. Here the page's lines are made
 * to agree first ([dominant], [aligned]); whether the agreed way is the right one, or its opposite, is then the recogniser's call
 * (see [PaddlePipeline]). Reading order is decided in the text's own frame ([readingBox]), so an upside-down page is read from its
 * own top, not from the picture's.
 */
internal object LineDirection {
    /**
     * The direction most of the page's text runs in, as a unit vector: the mean of the lines' directions weighted by their length,
     * taken on doubled angles so that a line and its reverse count the same. It points rightwards, or downwards for vertical lines,
     * which is the same first guess [Hulls.minAreaRect] makes for one line.
     */
    fun dominant(rects: List<OrientedRect>): Pt {
        var sumX = 0.0
        var sumY = 0.0
        for (rect in rects) {
            val angle = atan2(rect.u.y.toDouble(), rect.u.x.toDouble())
            val weight = rect.length.toDouble()
            sumX += weight * cos(2.0 * angle)
            sumY += weight * sin(2.0 * angle)
        }
        if (sumX == 0.0 && sumY == 0.0) return Pt(1f, 0f)
        val angle = 0.5 * atan2(sumY, sumX)
        var dx = cos(angle).toFloat()
        var dy = sin(angle).toFloat()
        if (dx < -AXIS || (abs(dx) <= AXIS && dy < 0f)) {
            dx = -dx
            dy = -dy
        }
        return Pt(dx, dy)
    }

    /** Each of [rects] turned, where needed, to run the way [direction] does rather than against it. */
    fun aligned(rects: List<OrientedRect>, direction: Pt): List<OrientedRect> =
        rects.map { if (it.u.x * direction.x + it.u.y * direction.y < 0f) it.reversed() else it }

    /**
     * The quarter turn, clockwise on the screen, that the text of a page whose lines run along [direction] sits at: 0 for text
     * read left to right, 90 for text read downwards (the page was turned a quarter clockwise), 180 for upside down, 270 for text
     * read upwards. Turning the picture back by the same amount anticlockwise makes the page upright.
     */
    fun quarterTurn(direction: Pt): Int {
        val degrees = Math.toDegrees(atan2(direction.y.toDouble(), direction.x.toDouble()))
        val quarters = (degrees / QUARTER).roundToInt()
        return Math.floorMod(quarters, TURNS) * QUARTER.toInt()
    }

    /**
     * [rect]'s box in the frame of the text that runs along [direction] - along the text, then down it - divided by [unit]. One
     * unit on both axes, as [ReadingOrder.blocks] requires (A3b-001); on an upright page it is the picture's own frame.
     */
    fun readingBox(rect: OrientedRect, direction: Pt, unit: Float): ReadingOrder.Box {
        var minAlong = Float.MAX_VALUE
        var maxAlong = -Float.MAX_VALUE
        var minAcross = Float.MAX_VALUE
        var maxAcross = -Float.MAX_VALUE
        for (corner in rect.corners()) {
            val along = corner.x * direction.x + corner.y * direction.y
            // Down the text: the direction turned a quarter clockwise on the screen, as OrientedRect.v is.
            val across = -corner.x * direction.y + corner.y * direction.x
            if (along < minAlong) minAlong = along
            if (along > maxAlong) maxAlong = along
            if (across < minAcross) minAcross = across
            if (across > maxAcross) maxAcross = across
        }
        return ReadingOrder.Box(minAlong / unit, minAcross / unit, maxAlong / unit, maxAcross / unit)
    }

    /** Within this of zero, a direction's x is taken as zero and the direction is made to point down. */
    private const val AXIS = 1e-3f
    private const val QUARTER = 90.0
    private const val TURNS = 4
}
