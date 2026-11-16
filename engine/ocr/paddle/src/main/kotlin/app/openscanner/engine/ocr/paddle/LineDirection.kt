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

    /**
     * Each of [rects] turned, where needed, to run the way [direction] does rather than against it.
     *
     * A box that lies across the page's text (more than 45 degrees from [direction]) is not a line of the page read along its long
     * side by default (round 4, O1). [Hulls.minAreaRect] makes the longer side the text's direction, so a box only a little taller
     * than wide - a lone "2", "27", an "x" in a check box, a table cell's single figure - was read sideways and lost. PaddleOCR
     * reads such a box upright unless it is at least [TALL] times taller than wide, and so does this: a box shorter than that along
     * its long side is turned to run with the page. A box at least that tall is vertical text (a form's number printed up the
     * margin, a turned table heading), read from the page's top towards its bottom, as PaddleOCR's anticlockwise turn of a tall
     * crop reads it.
     */
    fun aligned(rects: List<OrientedRect>, direction: Pt): List<OrientedRect> = rects.map { rect ->
        val along = rect.u.x * direction.x + rect.u.y * direction.y
        when {
            kotlin.math.abs(along) >= ACROSS_COS -> {
                if (along < 0f) rect.reversed() else rect
            }

            rect.length < TALL * rect.height -> {
                // u becomes the old v (across the long side) and v the old u reversed, so the frame stays right-handed.
                val turned = OrientedRect(rect.center, rect.v, Pt(-rect.u.x, -rect.u.y), rect.halfHeight, rect.halfLength)
                if (turned.u.x * direction.x + turned.u.y * direction.y < 0f) turned.reversed() else turned
            }

            else -> {
                // Down the page is the direction turned a quarter clockwise on the screen.
                val down = rect.u.x * -direction.y + rect.u.y * direction.x
                if (down < 0f) rect.reversed() else rect
            }
        }
    }

    /** A box whose long side is at least this many times its short side, lying across the page, is vertical text. */
    const val TALL = 1.5f

    /** cos 45 degrees: a box closer than this to the page's direction runs with it. */
    private const val ACROSS_COS = 0.70710677f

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
