// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stitch

import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/**
 * Stitching a till roll back together from overlapping pieces (M1 1.18-02): a long page is made up, cut into pieces the way a
 * person photographs it, the pieces are disturbed the way photographs are, and the stitch must give the roll back.
 */
class LongStitcherTest {
    private val width = 600

    /** A long page of distinct lines: each line has its own pattern of words, so no two stretches look alike. */
    private fun roll(height: Int, seed: Int): PixelImage {
        val random = Random(seed)
        val image = PixelImage.filled(width, height, 240, 238, 232)
        var y = 12
        while (y < height - 14) {
            var x = 30
            val ink = random.nextInt(20, 70)
            while (x < width - 40) {
                val word = random.nextInt(14, 70)
                val thick = random.nextInt(7, 13)
                for (dx in 0 until word) {
                    if (x + dx >= width - 30) break
                    for (dy in 0 until thick) image.set(x + dx, y + dy, ink, ink, ink + 6)
                }
                x += word + random.nextInt(8, 20)
            }
            y += random.nextInt(24, 36)
        }
        return image
    }

    private fun crop(
        image: PixelImage,
        top: Int,
        rows: Int,
        shift: Int = 0,
        gain: Int = 0,
        noise: Int = 0,
        seed: Int = 1,
    ): PixelImage {
        val random = Random(seed)
        val out = PixelImage.filled(image.width, rows, 240, 238, 232)
        for (y in 0 until rows) {
            for (x in 0 until image.width) {
                val sx = x - shift
                if (sx !in 0 until image.width) continue
                fun v(c: Int) = (c + gain + (if (noise > 0) random.nextInt(-noise, noise + 1) else 0)).coerceIn(0, 255)
                out.set(x, y, v(image.red(sx, top + y)), v(image.green(sx, top + y)), v(image.blue(sx, top + y)))
            }
        }
        return out
    }

    private fun meanError(a: PixelImage, b: PixelImage, rows: Int): Double {
        var sum = 0L
        var count = 0
        for (y in 0 until rows step 3) {
            for (x in 0 until a.width step 3) {
                sum += abs(a.grey(x, y) - b.grey(x, y))
                count++
            }
        }
        return sum.toDouble() / count
    }

    @Test
    fun four_overlapping_pieces_make_the_roll_back() {
        val whole = roll(3000, seed = 3)
        // Pieces of 900 rows starting every 700: 200 rows of overlap each.
        val pieces = listOf(0, 700, 1400, 2100).map { crop(whole, it, 900) }

        val result = LongStitcher.stitch(pieces) as LongStitcher.Result.Joined

        assertThat(result.image.height).isIn(com.google.common.collect.Range.closed(2996, 3004))
        assertThat(result.overlaps).hasSize(3)
        for (overlap in result.overlaps) assertThat(overlap).isIn(com.google.common.collect.Range.closed(197, 203))
        assertThat(meanError(result.image, whole, 2990)).isLessThan(4.0)
    }

    @Test
    fun a_camera_that_drifted_sideways_and_changed_its_exposure_is_followed() {
        val whole = roll(2800, seed = 5)
        val pieces = listOf(
            crop(whole, 0, 900),
            crop(whole, 650, 900, shift = 4, gain = -14, noise = 5, seed = 2),
            crop(whole, 1300, 900, shift = -3, gain = 10, noise = 5, seed = 3),
            crop(whole, 1900, 900, shift = 2, gain = -6, noise = 5, seed = 4),
        )

        val outcome = LongStitcher.stitch(pieces)
        check(outcome is LongStitcher.Result.Joined) {
            "${(outcome as LongStitcher.Result.Refused).reason} at ${outcome.join}: ${LongStitcher.diagnostics}"
        }
        val result = outcome

        assertThat(result.image.height).isIn(com.google.common.collect.Range.closed(2794, 2806))
        // The seams are not bands: the picture matches the roll to within the noise and the exposure we added.
        assertThat(meanError(result.image, whole, 2790)).isLessThan(12.0)
    }

    @Test
    fun pieces_of_different_widths_are_brought_to_the_first_ones() {
        val whole = roll(2000, seed = 7)
        val first = crop(whole, 0, 900)
        // The second photograph was taken at higher resolution: twice the pixels each way.
        val second = crop(whole, 700, 900)
        val doubled = PixelImage.filled(width * 2, 1800, 240, 238, 232)
        for (y in 0 until 1800) {
            for (x in 0 until width * 2) {
                doubled.set(x, y, second.red(x / 2, y / 2), second.green(x / 2, y / 2), second.blue(x / 2, y / 2))
            }
        }

        val result = LongStitcher.stitch(listOf(first, doubled)) as LongStitcher.Result.Joined

        assertThat(result.image.width).isEqualTo(width)
        assertThat(result.image.height).isIn(com.google.common.collect.Range.closed(1594, 1606))
    }

    @Test
    fun pieces_that_do_not_overlap_are_refused_not_guessed_at() {
        val a = crop(roll(2000, seed = 11), 0, 900)
        val b = crop(roll(2000, seed = 12), 0, 900)

        val result = LongStitcher.stitch(listOf(a, b))

        assertThat(result).isInstanceOf(LongStitcher.Result.Refused::class.java)
        assertThat((result as LongStitcher.Result.Refused).join).isEqualTo(0)
    }

    @Test
    fun a_roll_of_identical_lines_is_refused_because_the_overlap_could_be_anything() {
        // Every row the same: any overlap fits as well as any other.
        val flat = PixelImage.filled(width, 900, 240, 238, 232)
        for (y in 0 until 900 step 30) for (x in 40 until 560) for (dy in 0 until 8) flat.set(x, y + dy, 30, 30, 36)

        val result = LongStitcher.stitch(listOf(flat, flat.copy()))

        assertThat(result).isInstanceOf(LongStitcher.Result.Refused::class.java)
    }

    @Test
    fun a_roll_the_pixels_cannot_place_is_joined_where_its_text_says_it_overlaps() {
        val flat = PixelImage.filled(width, 900, 240, 238, 232)
        for (y in 0 until 900 step 30) for (x in 40 until 560) for (dy in 0 until 8) flat.set(x, y + dy, 30, 30, 36)

        val result = LongStitcher.stitch(listOf(flat, flat.copy()), hints = listOf(300))

        assertThat(result).isInstanceOf(LongStitcher.Result.Joined::class.java)
        assertThat((result as LongStitcher.Result.Joined).overlaps.single()).isIn(
            com.google.common.collect.Range.closed(300 - 12, 300 + 12),
        )
        assertThat(result.image.height).isEqualTo(1800 - result.overlaps.single())
    }

    @Test
    fun one_piece_is_not_a_stitch() {
        val result = LongStitcher.stitch(listOf(roll(900, seed = 1)))

        assertThat((result as LongStitcher.Result.Refused).reason).isEqualTo(LongStitcher.Failure.TOO_FEW_PIECES)
    }
}
