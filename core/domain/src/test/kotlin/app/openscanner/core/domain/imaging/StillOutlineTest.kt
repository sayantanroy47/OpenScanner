// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionHints
import app.openscanner.engine.imaging.DetectionSource
import app.openscanner.engine.imaging.DetectorRegistry
import app.openscanner.engine.imaging.DocumentDetector
import app.openscanner.engine.imaging.LumaImage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.math.hypot

/**
 * The still chain's own arithmetic (S4): the crop it looks at again, and the way answers found in a crop and in a shrunk picture are
 * mapped back to the still. A detector that reads the bright page's extreme points stands in for the model, so any error here is
 * the chain's, not a network's.
 */
class StillOutlineTest {
    private val w = 1280
    private val h = 960

    /** A light page, slightly turned, on a dark grainy table. */
    private val truth = listOf(Point(402f, 188f), Point(941f, 231f), Point(905f, 812f), Point(361f, 770f))

    private fun still(page: Boolean = true): LumaImage {
        val grain = java.util.Random(3)
        val pixels = ByteArray(w * h) { i ->
            val x = i % w + 0.5f
            val y = i / w + 0.5f
            (if (page && inside(x, y)) 220 else 60 + grain.nextInt(16)).toByte()
        }
        return LumaImage(w, h, pixels)
    }

    private fun inside(x: Float, y: Float) = (0 until 4).all { k ->
        val a = truth[k]
        val b = truth[(k + 1) % 4]
        (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x) >= 0f
    }

    /** Finds the bright region's extreme points along the diagonals, in fractions of whatever frame it is given. */
    private class BrightPage(val calls: MutableList<Pair<Int, Int>>) : DocumentDetector {
        override val source = DetectionSource.ML

        override suspend fun detect(frame: LumaImage): Detection {
            calls += frame.width to frame.height
            var tl = Int.MAX_VALUE to -1
            var tr = Int.MIN_VALUE to -1
            var br = Int.MIN_VALUE to -1
            var bl = Int.MAX_VALUE to -1
            for (i in 0 until frame.width * frame.height) {
                if ((frame.luminance[i].toInt() and 0xFF) < 140) continue
                val x = i % frame.width
                val y = i / frame.width
                if (x + y < tl.first) tl = x + y to i
                if (x - y > tr.first) tr = x - y to i
                if (x + y > br.first) br = x + y to i
                if (x - y < bl.first) bl = x - y to i
            }
            if (tl.second < 0) return Detection.fullFrame(source = DetectionSource.ML)
            fun p(i: Int) = Point((i % frame.width + 0.5f) / frame.width, (i / frame.width + 0.5f) / frame.height)
            return Detection(Quad(p(tl.second), p(tr.second), p(br.second), p(bl.second)), 0.9f, DetectionSource.ML)
        }
    }

    private fun worst(q: Quad) = q.points.zip(truth).maxOf { (p, t) -> hypot(p.x * w - t.x, p.y * h - t.y) }

    @Test
    fun the_page_found_in_a_shrunk_still_and_again_in_its_crop_lands_on_the_still_page() = runTest {
        val calls = mutableListOf<Pair<Int, Int>>()
        val registry = DetectorRegistry(listOf(BrightPage(calls)), preferMl = true)
        val found = StillOutline.detect(registry, still(), DetectionHints.NONE)!!
        // Within two and a half pixels of the 1,280-pixel still: the crop and both shrinks were mapped back exactly.
        assertThat(worst(found.quad)).isLessThan(2.5f)
        // First the whole still at 640, then the crop around the page, also at most 640.
        assertThat(calls.first()).isEqualTo(640 to 480)
        assertThat(calls.size).isAtLeast(2)
        assertThat(calls[1].first).isAtMost(640)
    }

    @Test
    fun a_still_with_no_page_has_no_outline() = runTest {
        val registry = DetectorRegistry(listOf(BrightPage(mutableListOf())), preferMl = true)
        assertThat(StillOutline.detect(registry, still(page = false), DetectionHints.NONE)).isNull()
    }

    @Test
    fun a_rough_outline_is_put_on_the_page_edges_without_a_corner_model() = runTest {
        val registry = DetectorRegistry(listOf(BrightPage(mutableListOf())), preferMl = true)
        val rough = Quad(
            Point(390f / w, 200f / h), Point(955f / w, 222f / h), Point(895f / w, 825f / h), Point(372f / w, 760f / h),
        )
        assertThat(worst(rough)).isGreaterThan(12f)
        assertThat(worst(StillOutline.refine(registry, still(), rough))).isLessThan(2.5f)
    }

    @Test
    fun an_outline_with_no_page_shape_is_never_offered_and_the_whole_picture_is_shown_for_a_look() = runTest {
        // As on D5's shadow_hand_b: the outline collapsed to a sliver along a shadow's edge, its corners bunched on the right.
        val sliver = Quad(Point(0.86f, 0.15f), Point(0.9f, 0.15f), Point(0.895f, 0.55f), Point(0.8f, 0.45f))
        val checked = StillOutline.refineChecked(null, still(page = false), sliver)
        assertThat(checked.quad).isEqualTo(Quad.FULL)
        assertThat(checked.doubtful).isTrue()
        // A good outline is still offered, put on the page's edges.
        val good = StillOutline.refineChecked(null, still(), Quad(truth[0].frac(), truth[1].frac(), truth[2].frac(), truth[3].frac()))
        assertThat(worst(good.quad)).isLessThan(1.5f)
    }

    @Test
    fun an_outline_on_the_print_of_a_scan_gives_the_whole_picture_with_no_doubt() = runTest {
        // S10, DT3's text_01: a page scanned edge to edge, print up to a narrow margin; the outline found cuts the text column.
        val pixels = ByteArray(w * h) { 235.toByte() }
        var y = 16
        while (y + 9 <= h - 16) {
            var x = 16 + (y / 26 % 3) * 9
            while (x + 34 <= w - 16) {
                for (yy in y until y + 9) for (xx in x until x + 34) if ((xx - x) % 5 < 3) pixels[yy * w + xx] = 40
                x += 46
            }
            y += 26
        }
        val scan = LumaImage(w, h, pixels)
        val cut = Quad(Point(0.12f, 0.05f), Point(0.95f, 0.06f), Point(0.95f, 0.95f), Point(0.12f, 0.96f))
        val checked = StillOutline.refineChecked(null, scan, cut)
        assertThat(checked.quad).isEqualTo(Quad.FULL)
        assertThat(checked.doubtful).isFalse()
        // The page on its table keeps its outline.
        val photo = StillOutline.refineChecked(null, still(), Quad(truth[0].frac(), truth[1].frac(), truth[2].frac(), truth[3].frac()))
        assertThat(photo.quad).isNotEqualTo(Quad.FULL)
    }

    private fun Point.frac() = Point(x / w, y / h)
}
