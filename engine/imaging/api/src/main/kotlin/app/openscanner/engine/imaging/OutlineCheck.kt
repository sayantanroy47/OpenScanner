// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Quad
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Whether an outline found in a still is probably not the page (S1-D02): a wrong object, a second document, or a page half
 * missed. Such an outline should not be taken without a look; the crop check opens on it with the corners to fix.
 *
 * Three things the app already has say it, combined as the mean of their z-scores (`tools/train/corner_refiner/gate.py`):
 * - how far the corner model had to move the corners the detector found (on the crop, `StillOutline` in core/domain):
 *   a detector that was sure is rarely moved far;
 * - how much of the outline's perimeter shows a step in brightness (a page edge) within three pixels;
 * - the same for its weakest side.
 *
 * Measured on 519 held-out photographs after the whole S1 chain (17 % of them with an outline more than 8 % of the page off
 * or tilted over 4 degrees): AUC 0.83; at [THRESHOLD] it flags 10 % of good outlines and 47 % of bad ones (Mendeley 45 %,
 * SmartDoc 58 %). Without the corner model only the weakest side is used: under [WEAKEST_SIDE_ALONE] it flags 10 % of
 * good and 43 % of bad.
 * The threshold was set on those same photographs, so the rates are for a first ship, not a guarantee.
 */
object OutlineCheck {
    /** The score above which an outline is doubtful. */
    const val THRESHOLD = 0.947f

    /**
     * The first look's own disagreement ([DocumentDetector.stillSpread]) above which an outline is doubtful whatever its edges say
     * (S8): the page mask's outline, its corner head and page_corners_v3 pointing at different pages, as a fraction of the picture.
     */
    const val SPREAD_LIMIT = 0.02f

    /** With no corner model: the weakest side's edge support under which an outline is doubtful. */
    const val WEAKEST_SIDE_ALONE = 0.3f

    private const val MOVE_MEAN = 0.01055f
    private const val MOVE_SD = 0.01227f
    private const val SUPPORT_MEAN = 0.90379f
    private const val SUPPORT_SD = 0.15636f
    private const val WEAKEST_MEAN = 0.76737f
    private const val WEAKEST_SD = 0.33012f
    private const val STATIONS = 64
    private const val REACH = 3
    private const val STEP = 8f
    private const val BLUR_SIGMA = 1.2
    private const val FIRST = 0.1f
    private const val LAST = 0.9f
    private const val EDGE_MARGIN = 2f

    /**
     * True when [fitted] (fractions of [still], the still at about 1,280 pixels) is probably not the page. [detected] is the
     * detector's outline and [placed] the corner model's, or null when the corner model did not run.
     */
    fun isDoubtful(still: LumaImage, detected: Quad, placed: Quad?, fitted: Quad, firstSpread: Float? = null): Boolean {
        if (firstSpread != null && firstSpread > SPREAD_LIMIT) return true
        val (support, weakest) = edgeSupport(still, fitted)
        if (placed == null) return weakest < WEAKEST_SIDE_ALONE
        return score(cornerMove(detected, placed, still.width, still.height), support, weakest) > THRESHOLD
    }

    /** The combined z-score; higher is more doubtful. */
    fun score(move: Float, support: Float, weakest: Float): Float =
        ((move - MOVE_MEAN) / MOVE_SD - (support - SUPPORT_MEAN) / SUPPORT_SD - (weakest - WEAKEST_MEAN) / WEAKEST_SD) / 3f

    /** The largest distance a corner moved from [a] to [b], as a share of the picture's diagonal. */
    fun cornerMove(a: Quad, b: Quad, width: Int, height: Int): Float =
        a.points.zip(b.points).maxOf { (p, q) -> hypot((p.x - q.x) * width, (p.y - q.y) * height) } /
            hypot(width.toFloat(), height.toFloat())

    /**
     * The share of [STATIONS] places along each side of [quad] where the brightness three pixels inside and three outside
     * differ by at least [STEP] grey levels, for the line or one within [REACH] pixels of it: over the whole outline, and
     * for its weakest side.
     */
    fun edgeSupport(still: LumaImage, quad: Quad): Pair<Float, Float> {
        val w = still.width
        val h = still.height
        val img = QuadRefiner.blurredOnce(still, BLUR_SIGMA)
        val xs = FloatArray(4) { quad.points[it].x * w }
        val ys = FloatArray(4) { quad.points[it].y * h }
        val cx = xs.average().toFloat()
        val cy = ys.average().toFloat()
        var hits = 0
        var weakest = 1f
        for (side in 0 until 4) {
            val ax = xs[side]
            val ay = ys[side]
            val dx = xs[(side + 1) % 4] - ax
            val dy = ys[(side + 1) % 4] - ay
            val length = hypot(dx, dy)
            if (length < 10f) {
                weakest = 0f
                continue
            }
            var nx = -dy / length
            var ny = dx / length
            if ((cx - (ax + dx / 2)) * nx + (cy - (ay + dy / 2)) * ny < 0f) {
                nx = -nx
                ny = -ny
            }
            var sideHits = 0
            for (k in 0 until STATIONS) {
                val t = FIRST + (LAST - FIRST) * k / (STATIONS - 1)
                val bx = ax + t * dx
                val by = ay + t * dy
                if (bx <= EDGE_MARGIN || bx >= w - 1 - EDGE_MARGIN || by <= EDGE_MARGIN || by >= h - 1 - EDGE_MARGIN) continue
                var best = 0f
                for (s in -REACH..REACH) {
                    val inner = QuadRefiner.sample(img, w, h, bx + (s + REACH) * nx, by + (s + REACH) * ny)
                    val outer = QuadRefiner.sample(img, w, h, bx + (s - REACH) * nx, by + (s - REACH) * ny)
                    best = max(best, abs(inner - outer))
                }
                if (best >= STEP) sideHits++
            }
            hits += sideHits
            weakest = min(weakest, sideHits.toFloat() / STATIONS)
        }
        return hits.toFloat() / (4 * STATIONS) to weakest
    }
}
