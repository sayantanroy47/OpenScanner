// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.hypot

class QuadRefinerTest {
    @Test
    fun the_narrow_band_shrinks_with_a_small_outline_and_stops_at_its_limit() {
        fun square(side: Float) = Quad(Point(0f, 0f), Point(side, 0f), Point(side, side), Point(0f, side))
        // Half the picture each way is half its diagonal, so 3.5 % of that is 1.75 % of the diagonal.
        assertThat(QuadRefiner.narrowBandFor(square(0.5f), 1280, 720)).isWithin(1e-4f).of(0.0175f)
        assertThat(QuadRefiner.narrowBandFor(square(1f), 1280, 720)).isEqualTo(QuadRefiner.NARROW_BAND)
    }

    private val w = 1200
    private val h = 900

    /** The page's real corners, in pixels: a sheet seen at an angle. */
    private val truth = listOf(
        Point(310f, 120f),
        Point(905f, 170f),
        Point(870f, 800f),
        Point(260f, 760f),
    )

    /**
     * A light page on a grainy mid-grey table, with lines of dark text inside its margins. The text makes steps stronger than
     * the page's own edge, which is what a side must not snap onto.
     */
    private fun scene(ruledBox: Boolean = false): LumaImage {
        val pixels = ByteArray(w * h)
        val grain = java.util.Random(0)
        val text = shrink(truth, 45f)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val px = x + 0.5f
                val py = y + 0.5f
                var v = if (inside(px, py, truth)) 225 else 90 + grain.nextInt(21)
                if (inside(px, py, text) && (y / 6) % 5 == 0 && x % 9 < 6) v = 60
                pixels[y * w + x] = v.toByte()
            }
        }
        if (ruledBox) {
            // A printed frame 25 px inside the page edge, as forms and posters have.
            val inner = shrink(truth, 25f)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val px = x + 0.5f
                    val py = y + 0.5f
                    if (inside(px, py, inner) && !inside(px, py, shrink(truth, 29f))) pixels[y * w + x] = 30
                }
            }
        }
        return LumaImage(w, h, pixels)
    }

    private fun inside(x: Float, y: Float, poly: List<Point>): Boolean = (0 until 4).all { i ->
        val a = poly[i]
        val b = poly[(i + 1) % 4]
        (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x) >= 0f
    }

    private fun shrink(poly: List<Point>, by: Float): List<Point> {
        val cx = poly.map { it.x }.average().toFloat()
        val cy = poly.map { it.y }.average().toFloat()
        return poly.map { p ->
            val d = hypot(p.x - cx, p.y - cy)
            Point(p.x + (cx - p.x) * by * 1.4f / d, p.y + (cy - p.y) * by * 1.4f / d)
        }
    }

    private fun fractions(points: List<Point>) =
        Quad(points[0], points[1], points[2], points[3]).let { q ->
            Quad.fromFloats(FloatArray(8) { i -> if (i % 2 == 0) q.toFloats()[i] / w else q.toFloats()[i] / h })
        }

    /** The worst corner's distance from the truth, in pixels. */
    private fun error(quad: Quad): Float = quad.points.zip(truth).maxOf { (p, t) -> hypot(p.x * w - t.x, p.y * h - t.y) }

    /** The detector's kind of answer: every corner a couple of percent off, in different directions. */
    private val rough = fractions(
        listOf(Point(290f, 140f), Point(930f, 150f), Point(850f, 825f), Point(275f, 735f)),
    )

    @Test
    fun a_rough_outline_lands_on_the_page_edges() {
        assertThat(error(rough)).isGreaterThan(25f)
        assertThat(error(QuadRefiner.refine(scene(), rough))).isLessThan(2.5f)
    }

    @Test
    fun a_frame_printed_inside_the_page_is_not_taken_for_its_edge() {
        assertThat(error(QuadRefiner.refine(scene(ruledBox = true), rough))).isLessThan(2.5f)
    }

    @Test
    fun a_plain_picture_keeps_the_detector_outline() {
        val flat = LumaImage(w, h, ByteArray(w * h) { 128.toByte() })
        assertThat(QuadRefiner.refine(flat, rough)).isEqualTo(rough)
    }

    @Test
    fun corners_already_close_are_finished_in_the_narrow_band_without_snapping_to_a_printed_frame() {
        // What the corner model hands over (S1): every corner a few pixels off.
        val near = fractions(
            listOf(Point(314f, 117f), Point(902f, 174f), Point(873f, 803f), Point(256f, 758f)),
        )
        assertThat(error(near)).isGreaterThan(4f)
        assertThat(error(QuadRefiner.refine(scene(ruledBox = true), near, QuadRefiner.NARROW_BAND))).isLessThan(2.5f)
        assertThat(error(QuadRefiner.refine(scene(), near, QuadRefiner.NARROW_BAND))).isLessThan(2.5f)
    }

    @Test
    fun an_exact_outline_stays_where_it_is() {
        assertThat(error(QuadRefiner.refine(scene(), fractions(truth)))).isLessThan(2.5f)
    }

    @Test
    fun one_still_is_blurred_once_however_many_fits_and_checks_read_it() {
        val still = scene()
        val first = QuadRefiner.blurredOnce(still, 1.2)
        assertThat(QuadRefiner.blurredOnce(still, 1.2)).isSameInstanceAs(first)
        assertThat(first).isEqualTo(QuadRefiner.gaussianBlur(still, 1.2))
        // Another picture, or another sigma, is blurred afresh.
        val other = LumaImage(w, h, still.luminance.copyOf())
        assertThat(QuadRefiner.blurredOnce(other, 1.2)).isNotSameInstanceAs(first)
        assertThat(QuadRefiner.blurredOnce(other, 2.0)).isEqualTo(QuadRefiner.gaussianBlur(other, 2.0))
    }

    @Test
    fun a_small_page_with_print_up_to_a_narrow_margin_is_fitted_to_the_paper_not_the_print() {
        val still = NarrowMargin.still()
        // What the corner model hands over: every corner two pixels or so off.
        val placed = NarrowMargin.quad(listOf(Point(502f, 178f), Point(798f, 192f), Point(792f, 558f), Point(493f, 552f)))
        val band = QuadRefiner.narrowBandFor(placed, NarrowMargin.W, NarrowMargin.H)
        // Read from the band's halves, the print makes the page look darker than the table and the sides go onto the print block.
        assertThat(NarrowMargin.error(QuadRefiner.refine(still, placed, band))).isGreaterThan(5f)
        // Read at the placed line, the margin is lighter than the table, and the sides land on the paper's edge.
        assertThat(NarrowMargin.error(QuadRefiner.refine(still, placed, band, nearPolarity = true))).isLessThan(2.5f)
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
