// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Dewarping on pages we bend ourselves (M1 1.17-03): a page of text lines is drawn, bowed by a known curve, and the operation
 * must find the curve and take it out. The measure is the one the plan names, baseline straightness: how far each line of text
 * strays from the straight line that best fits it, on average.
 */
class DewarpOpTest {
    private val width = 480
    private val height = 640
    private val lines = 12
    private val paper = 238

    /** A page of [lines] lines of "words": dark bars with gaps, as a text recogniser's detector sees text. */
    private fun page(seed: Int = 1): PixelImage {
        val random = Random(seed)
        val image = PixelImage.filled(width, height, paper, paper, paper)
        for (line in 0 until lines) {
            val y = lineY(line)
            var x = 40
            val right = if (line == lines - 1) width / 2 else width - 40
            while (x < right) {
                val word = random.nextInt(18, 60)
                for (dx in 0 until word) {
                    if (x + dx >= right) break
                    for (dy in 0 until TEXT_HEIGHT) image.set(x + dx, y + dy, 30, 30, 34)
                }
                x += word + random.nextInt(6, 12)
            }
        }
        return image
    }

    private fun lineY(line: Int): Int = 60 + line * (height - 140) / (lines - 1)

    /** The page as a camera would see it with its lines bowed by [curves]: the inverse of what the operation does. */
    private fun bend(flat: PixelImage, curves: PageCurves): PixelImage {
        val out = PixelImage.filled(width, height, paper, paper, paper)
        for (x in 0 until width) {
            val u = x / (width - 1f)
            val bow = DewarpOp.shape(u, curves.apex)
            val top = curves.top * height * bow
            val bottom = (height - 1) + curves.bottom * height * bow
            for (row in 0 until height) {
                // The row of the flat page that lands on this row of the bent one.
                val v = (row - top) / (bottom - top)
                val y = (v * (height - 1)).toInt()
                if (y < 0 || y >= height) continue
                out.set(x, row, flat.red(x, y), flat.green(x, y), flat.blue(x, y))
            }
        }
        return out
    }

    /** How far, on average, each line of text strays from its own straight line: the root mean square, in pixels. */
    private fun waviness(image: PixelImage): Double {
        val strips = 16
        var total = 0.0
        var count = 0
        for (line in 1 until lines - 1) {
            val nominal = lineY(line) + TEXT_HEIGHT / 2
            val xs = ArrayList<Double>()
            val ys = ArrayList<Double>()
            for (strip in 0 until strips) {
                val x0 = 40 + strip * (width - 80) / strips
                val x1 = 40 + (strip + 1) * (width - 80) / strips
                var weight = 0.0
                var moment = 0.0
                for (y in (nominal - SPACING / 2) until (nominal + SPACING / 2)) {
                    if (y !in 0 until height) continue
                    for (x in x0 until x1) {
                        val ink = (paper - image.grey(x, y)).coerceAtLeast(0)
                        weight += ink
                        moment += ink * y.toDouble()
                    }
                }
                if (weight > 0) {
                    xs += (x0 + x1) / 2.0
                    ys += moment / weight
                }
            }
            // The best straight line through the points; what is left over is waviness.
            val n = xs.size
            val mx = xs.average()
            val my = ys.average()
            val slope = xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) } / xs.sumOf { (it - mx) * (it - mx) }
            total += xs.indices.sumOf {
                val r = ys[it] - (my + slope * (xs[it] - mx))
                r * r
            }
            count += n
        }
        return sqrt(total / count)
    }

    @Test
    fun the_shape_is_zero_at_the_ends_and_one_at_the_apex() {
        for (apex in listOf(0.3f, 0.5f, 0.7f)) {
            assertThat(DewarpOp.shape(0f, apex)).isWithin(1e-4f).of(0f)
            assertThat(DewarpOp.shape(1f, apex)).isWithin(1e-4f).of(0f)
            assertThat(DewarpOp.shape(apex, apex)).isWithin(1e-4f).of(1f)
        }
    }

    @Test
    fun a_bowed_page_is_found_and_straightened_by_auto() {
        val bowed = bend(page(), PageCurves(top = 0.04f, bottom = 0.04f))
        val before = waviness(bowed)

        val estimate = CurveEstimator.estimate(bowed)!!
        val flat = DewarpOp().apply(bowed, OpParameters(DewarpOp.SCHEMA.normalise(emptyMap())), OpContext(false))
        val after = waviness(flat)

        // The bow, as a share of the page's height, is found to within a third.
        assertThat(estimate.top).isWithin(0.014f).of(0.04f)
        assertThat(estimate.bottom).isWithin(0.014f).of(0.04f)
        assertThat(before).isGreaterThan(6.0)
        assertThat(after).isLessThan(before * 0.3)
    }

    @Test
    fun a_page_bowed_the_other_way_is_straightened_too() {
        val bowed = bend(page(2), PageCurves(top = -0.035f, bottom = -0.035f))
        val before = waviness(bowed)

        val flat = DewarpOp().apply(bowed, OpParameters(DewarpOp.SCHEMA.normalise(emptyMap())), OpContext(false))

        assertThat(waviness(flat)).isLessThan(before * 0.35)
    }

    @Test
    fun the_handles_do_the_same_job_when_the_person_sets_them() {
        val bowed = bend(page(3), PageCurves(top = 0.04f, bottom = 0.04f))
        val before = waviness(bowed)
        val manual = OpParameters(
            DewarpOp.SCHEMA.normalise(mapOf("mode" to "manual", "top" to "0.04", "bottom" to "0.04")),
        )

        val flat = DewarpOp().apply(bowed, manual, OpContext(false))

        assertThat(waviness(flat)).isLessThan(before * 0.25)
    }

    @Test
    fun a_page_that_is_already_straight_is_left_exactly_as_it_was() {
        val straight = page(4)

        val result = DewarpOp().apply(straight, OpParameters(DewarpOp.SCHEMA.normalise(emptyMap())), OpContext(false))

        assertThat(result).isSameInstanceAs(straight)
    }

    @Test
    fun a_page_with_no_text_is_left_alone_not_guessed_at() {
        val blank = PixelImage.filled(width, height, paper, paper, paper)

        assertThat(CurveEstimator.estimate(blank)).isNull()
        assertThat(DewarpOp().apply(blank, OpParameters(DewarpOp.SCHEMA.normalise(emptyMap())), OpContext(false)))
            .isSameInstanceAs(blank)
    }

    @Test
    fun a_page_of_scattered_marks_that_make_no_curve_is_not_bent() {
        val random = Random(9)
        val scattered = PixelImage.filled(width, height, paper, paper, paper)
        repeat(900) {
            val x = random.nextInt(40, width - 40)
            val y = random.nextInt(40, height - 40)
            for (d in 0 until 4) scattered.set(x + d, y, 30, 30, 30)
        }

        val result = DewarpOp().apply(scattered, OpParameters(DewarpOp.SCHEMA.normalise(emptyMap())), OpContext(false))

        // Whatever it decides, it must not make the page worse: no curve found, or one so slight it changes nothing.
        val changed = (0 until width * height * 3).count {
            abs((result.rgb[it].toInt() and 0xFF) - (scattered.rgb[it].toInt() and 0xFF)) >
                40
        }
        assertThat(changed).isLessThan(width * height / 20)
    }

    private companion object {
        const val TEXT_HEIGHT = 9
        const val SPACING = 40
    }
}
