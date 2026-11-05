// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.passport

import app.openscanner.engine.imaging.LumaImage
import kotlin.math.max

/**
 * Whether a picture shows a machine-readable zone (M1 1.14): two (or three) long lines of print, one above the other, each
 * running unbroken across most of the page - the zone is filled to the end with `<`, so unlike the data page's fields it
 * has no gaps.
 *
 * It is a look at the shape of the print, not a reading: it says the lines are in the picture, so the camera can warn the
 * moment a shot cut them off or a reflection broke them, rather than after the recogniser has failed. A row is "zone-like"
 * when it crosses many marks spread over at least [MIN_SPAN] of the picture's width with no gap wider than [MAX_GAP]; rows
 * like that in a run are one line; two lines of about the same height, close together, are a zone.
 */
object ZoneCheck {
    fun seen(image: LumaImage): Boolean {
        val w = image.width
        val h = image.height
        if (w < MIN_SIDE || h < MIN_SIDE) return false
        val threshold = darkThreshold(image)
        val zoneLike = BooleanArray(h) { y -> zoneLikeRow(image, y, threshold) }
        val lines = ArrayList<IntRange>()
        var y = 0
        while (y < h) {
            if (!zoneLike[y]) {
                y++
                continue
            }
            val start = y
            while (y < h && zoneLike[y]) y++
            if (y - start >= MIN_LINE_ROWS) lines += start until y
        }
        return lines.zipWithNext().any { (a, b) ->
            val ha = a.last - a.first + 1
            val hb = b.last - b.first + 1
            val similar = max(ha, hb) <= 2 * minOf(ha, hb)
            val close = b.first - a.last <= 2 * max(ha, hb)
            similar && close
        }
    }

    /** Darker than this is ink: halfway between the page's darkest and its usual paper, from a coarse histogram. */
    private fun darkThreshold(image: LumaImage): Int {
        val histogram = IntArray(256)
        for (b in image.luminance) histogram[b.toInt() and 0xFF]++
        val total = image.luminance.size
        var seen = 0
        // -1 until the first level that holds the darkest share is found: a picture whose darkest level is 0 must not be read as 1.
        var dark = -1
        var paper = 255
        for (v in 0..255) {
            seen += histogram[v]
            if (seen >= total * DARK_SHARE && dark < 0) dark = v
            if (seen >= total * PAPER_SHARE) {
                paper = v
                break
            }
        }
        return (dark + paper) / 2
    }

    private fun zoneLikeRow(image: LumaImage, y: Int, threshold: Int): Boolean {
        val w = image.width
        val row = y * w
        var marks = 0
        var first = -1
        var last = -1
        var widestGap = 0
        var inMark = false
        for (x in 0 until w) {
            val ink = (image.luminance[row + x].toInt() and 0xFF) < threshold
            if (ink && !inMark) {
                marks++
                if (first >= 0) widestGap = max(widestGap, x - last)
                if (first < 0) first = x
            }
            if (ink) last = x
            inMark = ink
        }
        if (marks < MIN_MARKS || first < 0) return false
        return last - first >= w * MIN_SPAN && widestGap <= w * MAX_GAP
    }

    private const val MIN_SIDE = 64
    private const val MIN_MARKS = 30
    private const val MIN_SPAN = 0.55f
    private const val MAX_GAP = 0.06f
    private const val MIN_LINE_ROWS = 2
    private const val DARK_SHARE = 0.02f
    private const val PAPER_SHARE = 0.6f
}
