// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The last look at an outline's sides (S7): a side left on the table's own edge moves onto the paper, a right one stays, a curled
 * end leaves no table, and a picture with no page edge keeps the outline it was given.
 */
class EdgeSnapTest {
    private val w = 1200
    private val h = 900

    /** The page's real corners, in pixels: a sheet seen at an angle. */
    private val truth = listOf(Point(310f, 120f), Point(905f, 170f), Point(870f, 800f), Point(260f, 760f))

    private fun inside(x: Float, y: Float, poly: List<Point>) = (0 until 4).all { k ->
        val a = poly[k]
        val b = poly[(k + 1) % 4]
        (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x) >= 0f
    }

    /** [p] moved [by] pixels along the left side's outward normal (to the left, for this page). */
    private fun leftOut(p: Point, by: Float): Point {
        val a = truth[3]
        val b = truth[0]
        val len = hypot(b.x - a.x, b.y - a.y)
        // The left side runs from bottom-left up to top-left; this normal to it points away from the page.
        return Point(p.x + by * (b.y - a.y) / len, p.y - by * (b.x - a.x) / len)
    }

    /**
     * A light page with dark lines of text on a grainy table. [stripe]: a lighter strip of table along the page's left side, from
     * 18 to 8 pixels out, the kind of second edge (a poster's border, the sheet below) a side could settle on. [bite]: the lower
     * third of the right side curls in by up to this many pixels.
     */
    private fun scene(stripe: Boolean = false, bite: Float = 0f, page: Boolean = true): LumaImage {
        val pixels = ByteArray(w * h)
        val grain = java.util.Random(0)
        val far = listOf(leftOut(truth[0], 18f), truth[1], truth[2], leftOut(truth[3], 18f))
        val near = listOf(leftOut(truth[0], 8f), truth[1], truth[2], leftOut(truth[3], 8f))
        for (y in 0 until h) {
            for (x in 0 until w) {
                val px = x + 0.5f
                val py = y + 0.5f
                var v = 90 + grain.nextInt(21)
                if (stripe && inside(px, py, far) && !inside(px, py, near)) v = 135 + grain.nextInt(11)
                if (page && inside(px, py, truth) && !bitten(px, py, bite)) {
                    v = 225
                    if (x in 380..800 && (y / 7) % 4 == 0 && x % 9 < 6 && y in 200..700) v = 60
                }
                pixels[y * w + x] = v.toByte()
            }
        }
        return LumaImage(w, h, pixels)
    }

    /** True where the right side's curl has taken the paper away: within [bite] of the right side, growing over its lower third. */
    private fun bitten(x: Float, y: Float, bite: Float): Boolean {
        if (bite <= 0f) return false
        val a = truth[1]
        val b = truth[2]
        val t = ((x - a.x) * (b.x - a.x) + (y - a.y) * (b.y - a.y)) / ((b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y))
        if (t < 2f / 3f) return false
        val depth = bite * (t - 2f / 3f) * 3f
        val len = hypot(b.x - a.x, b.y - a.y)
        val distanceInside = ((b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)) / len
        return distanceInside < depth
    }

    private fun quadOf(points: List<Point>) =
        Quad(points[0].frac(), points[1].frac(), points[2].frac(), points[3].frac())

    private fun Point.frac() = Point(x / w, y / h)

    private fun Quad.px() = points.map { Point(it.x * w, it.y * h) }

    private fun worst(q: Quad) = q.px().zip(truth).maxOf { (p, t) -> hypot(p.x - t.x, p.y - t.y) }

    @Test
    fun a_side_left_on_an_edge_of_the_table_moves_onto_the_paper() {
        val still = scene(stripe = true)
        // The left side sits on the table's lighter strip, 18 pixels off the paper: the step there has the paper's polarity.
        val off = quadOf(listOf(leftOut(truth[0], 18f), truth[1], truth[2], leftOut(truth[3], 18f)))
        assertThat(worst(off)).isGreaterThan(17f)
        val snapped = EdgeSnap.snap(still, off)
        assertThat(worst(snapped)).isLessThan(1.5f)
    }

    @Test
    fun an_outline_on_the_paper_stays_on_it() {
        val snapped = EdgeSnap.snap(scene(stripe = true), quadOf(truth))
        assertThat(worst(snapped)).isLessThan(1.5f)
    }

    @Test
    fun a_curled_end_is_cut_rather_than_leaving_table_in_the_page() {
        val bite = 8f
        val snapped = EdgeSnap.snap(scene(bite = bite), quadOf(truth)).px()
        // The right side moves in, parallel, towards the curl: at its lower end it is now most of the way to the paper.
        val len = hypot(truth[2].x - truth[1].x, truth[2].y - truth[1].y)
        fun inward(p: Point) = ((truth[2].x - truth[1].x) * (p.y - truth[1].y) - (truth[2].y - truth[1].y) * (p.x - truth[1].x)) / len
        val atTop = inward(snapped[1])
        val atBottom = inward(snapped[2])
        assertThat(atBottom).isGreaterThan(bite * 0.6f)
        // It moved, it did not turn: both ends moved in by about the same, and by no more than the envelope allows.
        assertThat(abs(atTop - atBottom)).isLessThan(2.5f)
        assertThat(atBottom).isAtMost(EdgeSnap.ENVELOPE_MAX * 640f + 0.5f)
        // The other three sides stay on the paper.
        assertThat(hypot(snapped[0].x - truth[0].x, snapped[0].y - truth[0].y)).isLessThan(1.5f)
        assertThat(hypot(snapped[3].x - truth[3].x, snapped[3].y - truth[3].y)).isLessThan(1.5f)
    }

    @Test
    fun a_picture_with_no_page_edge_keeps_the_outline_it_was_given() {
        val off = quadOf(listOf(leftOut(truth[0], 10f), truth[1], truth[2], leftOut(truth[3], 10f)))
        assertThat(EdgeSnap.snap(scene(page = false), off)).isEqualTo(off)
    }

    @Test
    fun a_tiny_outline_is_left_alone() {
        val tiny = Quad(Point(0.5f, 0.5f), Point(0.52f, 0.5f), Point(0.52f, 0.52f), Point(0.5f, 0.52f))
        assertThat(EdgeSnap.snap(scene(), tiny)).isEqualTo(tiny)
    }

    /**
     * D5's (77): a sheet held against a light wall, bent along the middle of its right side, with a dark poster behind that stretch
     * only. The paper's edge shows against the poster and nowhere else, and there it runs at a slant; a straight side read off it
     * would cut 35 pixels into the paper at the bottom.
     */
    private fun bentSheet(): LumaImage {
        val pixels = ByteArray(w * h)
        val grain = java.util.Random(1)
        val a = truth[1]
        val b = truth[2]
        val len = hypot(b.x - a.x, b.y - a.y)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val px = x + 0.5f
                val py = y + 0.5f
                val t = ((px - a.x) * (b.x - a.x) + (py - a.y) * (b.y - a.y)) / (len * len)
                val depth = ((b.x - a.x) * (py - a.y) - (b.y - a.y) * (px - a.x)) / len
                val bend = if (t in 0.3f..0.7f) 20f * (t - 0.3f) / 0.4f else 0f
                var v = 213 + grain.nextInt(5)
                if (t in 0.25f..0.75f && depth < 0f && depth > -80f) v = 60 + grain.nextInt(11)
                if (inside(px, py, truth) && depth >= bend) v = 225
                pixels[y * w + x] = v.toByte()
            }
        }
        return LumaImage(w, h, pixels)
    }

    @Test
    fun a_side_bent_in_the_middle_is_not_straightened_through_the_paper() {
        val snapped = EdgeSnap.snap(bentSheet(), quadOf(truth)).px()
        assertThat(hypot(snapped[1].x - truth[1].x, snapped[1].y - truth[1].y)).isLessThan(1.5f)
        assertThat(hypot(snapped[2].x - truth[2].x, snapped[2].y - truth[2].y)).isLessThan(1.5f)
    }

    /**
     * A light page on a light table, with a dark picture printed along its left side from 10 pixels in: the left side's inner band is
     * then darker than the table, though the page as a whole is lighter (S8, SmartDoc's magazine pages).
     */
    private fun pictureAlongTheLeft(): LumaImage {
        val pixels = ByteArray(w * h)
        val grain = java.util.Random(3)
        val a = truth[3]
        val b = truth[0]
        val len = hypot(b.x - a.x, b.y - a.y)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val px = x + 0.5f
                val py = y + 0.5f
                var v = 175 + grain.nextInt(11)
                if (inside(px, py, truth)) {
                    v = 225
                    val into = ((b.x - a.x) * (py - a.y) - (b.y - a.y) * (px - a.x)) / len
                    val t = ((px - a.x) * (b.x - a.x) + (py - a.y) * (b.y - a.y)) / (len * len)
                    if (into in 10f..160f && t in 0.04f..0.96f) v = 45
                }
                pixels[y * w + x] = v.toByte()
            }
        }
        return LumaImage(w, h, pixels)
    }

    @Test
    fun a_picture_printed_along_a_side_does_not_pull_the_side_onto_its_edge() {
        val snapped = EdgeSnap.snap(pictureAlongTheLeft(), quadOf(truth)).px()
        // The left side stays on the paper's edge; it is not moved 10 pixels in onto the picture.
        assertThat(hypot(snapped[0].x - truth[0].x, snapped[0].y - truth[0].y)).isLessThan(2.5f)
        assertThat(hypot(snapped[3].x - truth[3].x, snapped[3].y - truth[3].y)).isLessThan(2.5f)
    }

    @Test
    fun a_small_page_with_print_up_to_a_narrow_margin_keeps_its_sides_on_the_paper() {
        val still = NarrowMargin.still()
        val onPaper = NarrowMargin.quad(NarrowMargin.page)
        // The sides voting with the band's inner third (print) took the print block's edge for the paper's.
        assertThat(NarrowMargin.error(EdgeSnap.snap(still, onPaper))).isGreaterThan(5f)
        assertThat(NarrowMargin.error(EdgeSnap.snap(still, onPaper, nearPolarity = true))).isLessThan(2.5f)
    }

    /**
     * S9: a small light page (about a tenth of a 1,280 x 720 still) on a light table, with a block of print 8 pixels inside each of
     * its edges: a magazine page's narrow margin. The band's inner part is print, darker than the table.
     */
    private object NarrowMargin {
        const val W = 1280
        const val H = 720
        val page = listOf(Point(500f, 180f), Point(800f, 190f), Point(790f, 560f), Point(495f, 550f))

        private fun inside(x: Float, y: Float, poly: List<Point>) = (0 until 4).all { k ->
            val a = poly[k]
            val b = poly[(k + 1) % 4]
            (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x) >= 0f
        }

        /** [poly] with every side moved [by] pixels inward. */
        private fun inset(poly: List<Point>, by: Float): List<Point> {
            val lines = (0 until 4).map { k ->
                val a = poly[k]
                val b = poly[(k + 1) % 4]
                val len = hypot(b.x - a.x, b.y - a.y)
                val nx = -(b.y - a.y) / len
                val ny = (b.x - a.x) / len
                floatArrayOf(a.x + nx * by, a.y + ny * by, b.x + nx * by, b.y + ny * by)
            }
            return (0 until 4).map { k ->
                val p = lines[(k + 3) % 4]
                val q = lines[k]
                val d1x = p[2] - p[0]
                val d1y = p[3] - p[1]
                val d2x = q[2] - q[0]
                val d2y = q[3] - q[1]
                val t = ((q[0] - p[0]) * d2y - (q[1] - p[1]) * d2x) / (d1x * d2y - d1y * d2x)
                Point(p[0] + t * d1x, p[1] + t * d1y)
            }
        }

        fun still(): LumaImage {
            val print = inset(page, 8f)
            val grain = java.util.Random(3)
            val pixels = ByteArray(W * H)
            for (y in 0 until H) {
                for (x in 0 until W) {
                    val px = x + 0.5f
                    val py = y + 0.5f
                    val v = when {
                        inside(px, py, print) -> 100
                        inside(px, py, page) -> 235
                        else -> 200 + grain.nextInt(11)
                    }
                    pixels[y * W + x] = v.toByte()
                }
            }
            return LumaImage(W, H, pixels)
        }

        fun quad(points: List<Point>) = Quad(
            Point(points[0].x / W, points[0].y / H),
            Point(points[1].x / W, points[1].y / H),
            Point(points[2].x / W, points[2].y / H),
            Point(points[3].x / W, points[3].y / H),
        )

        fun error(q: Quad): Float = q.points.zip(page).maxOf { (p, t) -> hypot(p.x * W - t.x, p.y * H - t.y) }
    }
}
