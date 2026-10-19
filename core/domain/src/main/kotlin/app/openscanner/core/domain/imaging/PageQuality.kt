// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.model.Quad
import app.openscanner.core.model.QualityFlag
import app.openscanner.engine.imaging.LumaImage
import kotlin.math.min

/**
 * The after-the-fact check on a captured page (FR-CAP-008, M1 1.4-07).
 *
 * The live guidance asks "is this a good moment to shoot?" on a small frame. This asks "was the picture that
 * resulted good?" on the saved one, which is a different question with a different answer: the shutter has its own
 * latency, the sensor delivers more detail than the analysis stream showed, and a hand can move in the 100 ms
 * between a good frame and a sharp one. The result is advice, never a gate: a page is flagged so the tray can
 * offer a retake, and the user can wave it away.
 *
 * Each test reads only the page region, because a page photographed against a bright window is not glared and a
 * page on a blurred desk is not blurry.
 */
object PageQuality {
    /**
     * Laplacian variance below which the page is blurry, on the 0-255 scale at [ANALYSIS_EDGE] pixels.
     *
     * Text is the signal: a page of printed text has a variance in the hundreds, a handwritten page tens, and a
     * blank page almost none, so a uniformly blank page would be called blurry. That is why the check also
     * requires the page to contain *some* edge energy before it can fail on blur: see [BLANK_VARIANCE].
     */
    const val BLUR_VARIANCE_FLOOR = 40f

    /** Below this the page has no detail at all (blank paper), and nothing can be said about focus. */
    const val BLANK_VARIANCE = 3f

    /** The share of a page's pixels that are blown out before it counts as glared. */
    const val GLARE_SHARE = 0.04f

    /** The long edge, in pixels, the check works at; the caller shrinks the page to about this. */
    const val ANALYSIS_EDGE = 800

    private const val SATURATED = 252

    /** How close a corner is to the picture's border before the page counts as running off it. */
    private const val BORDER_MARGIN = 0.004f

    fun assess(frame: LumaImage, quad: Quad, pageFound: Boolean): Int {
        var flags = 0
        val region = Region.of(quad, frame.width, frame.height)
        val variance = laplacianVariance(frame, region)
        if (variance in BLANK_VARIANCE..BLUR_VARIANCE_FLOOR) flags = flags or QualityFlag.BLURRY
        if (saturatedShare(frame, region) > GLARE_SHARE && hasTextureOutsideSaturation(frame, region)) {
            flags = flags or QualityFlag.GLARE
        }
        if (pageFound && touchesBorder(quad)) flags = flags or QualityFlag.CUT_OFF
        return flags
    }

    private class Region(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        companion object {
            fun of(quad: Quad, width: Int, height: Int): Region {
                val xs = quad.points.map { it.x }
                val ys = quad.points.map { it.y }
                // The bounding box, pulled in by a tenth of its size on every side: the page's own edges and
                // whatever lies just past them are not page content, and they dominate a Laplacian.
                val l = xs.min() * width
                val r = xs.max() * width
                val t = ys.min() * height
                val b = ys.max() * height
                val insetX = (r - l) * INSET
                val insetY = (b - t) * INSET
                return Region(
                    (l + insetX).toInt().coerceIn(1, width - 2),
                    (t + insetY).toInt().coerceIn(1, height - 2),
                    (r - insetX).toInt().coerceIn(2, width - 1),
                    (b - insetY).toInt().coerceIn(2, height - 1),
                )
            }

            private const val INSET = 0.1f
        }
    }

    private fun laplacianVariance(frame: LumaImage, region: Region): Float {
        var sum = 0.0
        var sumSquares = 0.0
        var count = 0
        for (y in region.top until region.bottom) {
            for (x in region.left until region.right) {
                val laplacian = 4 * frame[x, y] - frame[x - 1, y] - frame[x + 1, y] - frame[x, y - 1] - frame[x, y + 1]
                sum += laplacian
                sumSquares += laplacian.toDouble() * laplacian
                count++
            }
        }
        if (count == 0) return 0f
        val mean = sum / count
        return (sumSquares / count - mean * mean).coerceAtLeast(0.0).toFloat()
    }

    private fun saturatedShare(frame: LumaImage, region: Region): Float {
        var saturated = 0
        var count = 0
        for (y in region.top until region.bottom) {
            for (x in region.left until region.right) {
                if (frame[x, y] >= SATURATED) saturated++
                count++
            }
        }
        return if (count == 0) 0f else saturated.toFloat() / count
    }

    /**
     * True when the saturated pixels are a patch inside a page that otherwise has detail. A page that is white
     * paper with little print is mostly saturated under a lamp, and that is correct exposure, not a reflection;
     * what distinguishes glare is a bright region next to a region that still shows text.
     */
    private fun hasTextureOutsideSaturation(frame: LumaImage, region: Region): Boolean {
        var textured = 0
        var count = 0
        for (y in region.top until region.bottom step 2) {
            for (x in region.left until region.right step 2) {
                count++
                val here = frame[x, y]
                val stepX = abs(here - frame[x - 1, y])
                val stepY = abs(here - frame[x, y - 1])
                if (here < SATURATED && (stepX > TEXT_STEP || stepY > TEXT_STEP)) textured++
            }
        }
        return count > 0 && textured.toFloat() / count > MIN_TEXTURE_SHARE
    }

    private fun abs(v: Int) = if (v < 0) -v else v

    /** True when any corner sits on the picture's border: the page continues past what was photographed. */
    private fun touchesBorder(quad: Quad): Boolean = quad.points.any {
        min(it.x, 1f - it.x) <= BORDER_MARGIN || min(it.y, 1f - it.y) <= BORDER_MARGIN
    }

    private const val TEXT_STEP = 40
    private const val MIN_TEXTURE_SHARE = 0.01f
}
