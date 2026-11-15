// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.photo

import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * Glare fusion on drawn photographs (M1 1.20-01, FR-CAP-022).
 *
 * The scene is a coloured, textured picture; each shot is the scene slid a little and with a different glossy hotspot on it
 * (white, soft-edged). The eval number is the plan's: the glare area of the result against that of a single shot.
 */
class GlareFusionTest {
    private val width = 360
    private val height = 270

    /** A picture with colour, edges and fine texture, so that registration has something to hold on to. */
    private fun scene(): PixelImage {
        val image = PixelImage.filled(width + 40, height + 40, 0, 0, 0)
        val random = Random(7)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val band = ((x / 40) + (y / 30)) % 3
                val base = when (band) {
                    0 -> intArrayOf(150, 70, 60)
                    1 -> intArrayOf(60, 120, 90)
                    else -> intArrayOf(70, 80, 160)
                }
                val wave = (sin(x / 7.0) * 18 + sin(y / 5.0) * 14).toInt()
                val noise = random.nextInt(-8, 9)
                image.set(
                    x,
                    y,
                    (base[0] + wave + noise).coerceIn(0, 215),
                    (base[1] + wave + noise).coerceIn(0, 215),
                    (base[2] + wave + noise).coerceIn(0, 215),
                )
            }
        }
        return image
    }

    /** The scene seen from (ox, oy), with a hotspot of [radius] at [spot] (in the shot's own pixels). */
    private fun shot(
        scene: PixelImage,
        ox: Int,
        oy: Int,
        spot: Pair<Int, Int>?,
        radius: Int = 40,
        exposure: Float = 1f,
    ) = PixelImage.filled(width, height, 0, 0, 0).also { out ->
        for (y in 0 until height) {
            for (x in 0 until width) {
                var r = (scene.red(x + ox, y + oy) * exposure).toInt().coerceIn(0, 255)
                var g = (scene.green(x + ox, y + oy) * exposure).toInt().coerceIn(0, 255)
                var b = (scene.blue(x + ox, y + oy) * exposure).toInt().coerceIn(0, 255)
                if (spot != null) {
                    val d = hypot((x - spot.first).toDouble(), (y - spot.second).toDouble())
                    // Opaque white in the middle, a soft fall-off over twelve pixels.
                    val alpha = ((radius + 12 - d) / 12.0).coerceIn(0.0, 1.0)
                    r = (r + (255 - r) * alpha).toInt()
                    g = (g + (255 - g) * alpha).toInt()
                    b = (b + (255 - b) * alpha).toInt()
                }
                out.set(x, y, r, g, b)
            }
        }
    }

    @Test
    fun three_shots_with_hotspots_in_different_places_lose_at_least_eighty_percent_of_the_glare() {
        val s = scene()
        val shots = listOf(
            shot(s, 20, 20, 90 to 80),
            shot(s, 25, 17, 270 to 190),
            shot(s, 15, 24, 180 to 140),
        )

        val result = GlareFusion.fuse(shots) as GlareFusion.Result.Fused

        assertThat(result.report.glareBefore.all { it > 0.03f }).isTrue()
        assertThat(result.report.reduction).isAtLeast(0.8f)
        assertThat(result.report.glareAfter).isLessThan(0.006f)
    }

    @Test
    fun the_slide_of_each_shot_is_found() {
        val s = scene()
        val shots = listOf(shot(s, 20, 20, 90 to 80), shot(s, 25, 17, 270 to 190), shot(s, 15, 24, 180 to 140))

        val result = GlareFusion.fuse(shots) as GlareFusion.Result.Fused

        // The second shot sees the scene 5 to the right and 3 up of the first: the first's pixel (x, y) is the second's (x - 5, y + 3).
        assertThat(result.report.shifts[1]).isEqualTo(-5 to 3)
        assertThat(result.report.shifts[2]).isEqualTo(5 to -4)
    }

    @Test
    fun where_the_glare_was_the_picture_underneath_comes_back() {
        val s = scene()
        val shots = listOf(shot(s, 20, 20, 90 to 80), shot(s, 25, 17, 270 to 190), shot(s, 15, 24, 180 to 140))
        val clean = shot(s, 20, 20, null)

        val result = GlareFusion.fuse(shots) as GlareFusion.Result.Fused

        var total = 0L
        var n = 0
        for (y in 45 until 115) {
            for (x in 55 until 125) {
                total += abs(result.image.grey(x, y) - clean.grey(x, y))
                n++
            }
        }
        assertThat(total.toDouble() / n).isLessThan(12.0)
    }

    @Test
    fun where_the_first_shot_is_clean_it_is_kept_exactly() {
        val s = scene()
        val shots = listOf(shot(s, 20, 20, 90 to 80), shot(s, 25, 17, 270 to 190))

        val result = GlareFusion.fuse(shots) as GlareFusion.Result.Fused

        // Far from the first shot's hotspot: untouched.
        for (y in 150 until 260 step 5) {
            for (x in 150 until 340 step 5) {
                assertThat(result.image.red(x, y)).isEqualTo(shots[0].red(x, y))
            }
        }
    }

    @Test
    fun a_shot_with_a_different_exposure_is_matched_to_the_first() {
        val s = scene()
        val shots = listOf(shot(s, 20, 20, 90 to 80), shot(s, 20, 20, 270 to 190, exposure = 0.85f))
        val clean = shot(s, 20, 20, null)

        val result = GlareFusion.fuse(shots) as GlareFusion.Result.Fused

        // The first shot's hotspot is filled from the darker shot, brought to the first one's level.
        var total = 0L
        var n = 0
        for (y in 50 until 110) {
            for (x in 60 until 120) {
                total += abs(result.image.grey(x, y) - clean.grey(x, y))
                n++
            }
        }
        assertThat(total.toDouble() / n).isLessThan(10.0)
    }

    @Test
    fun a_hotspot_in_the_same_place_in_every_shot_cannot_be_removed_and_the_report_says_so() {
        val s = scene()
        val shots = listOf(shot(s, 20, 20, 150 to 120), shot(s, 20, 20, 150 to 120), shot(s, 20, 20, 150 to 120))

        val result = GlareFusion.fuse(shots) as GlareFusion.Result.Fused

        assertThat(result.report.reduction).isLessThan(0.1f)
    }

    @Test
    fun shots_of_different_pictures_are_refused() {
        val a = shot(scene(), 20, 20, null)
        val b = PixelImage.filled(width, height, 0, 0, 0).also {
            val noise = Random(99)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val v = noise.nextInt(0, 200)
                    it.set(x, y, v, 200 - v, (v * 3) % 200)
                }
            }
        }

        val result = GlareFusion.fuse(listOf(a, b))

        assertThat((result as GlareFusion.Result.Refused).reason).isEqualTo(GlareFusion.Failure.DO_NOT_MATCH)
    }

    @Test
    fun one_shot_is_not_enough_and_a_different_shape_is_refused() {
        val a = shot(scene(), 20, 20, null)
        assertThat((GlareFusion.fuse(listOf(a)) as GlareFusion.Result.Refused).reason)
            .isEqualTo(GlareFusion.Failure.NOT_ENOUGH_SHOTS)
        val tall = PixelImage.filled(100, 300, 90, 90, 90)
        assertThat((GlareFusion.fuse(listOf(a, tall)) as GlareFusion.Result.Refused).reason)
            .isEqualTo(GlareFusion.Failure.DIFFERENT_SHAPES)
    }

    @Test
    fun a_white_object_in_the_picture_is_not_a_reason_to_change_anything() {
        // A white border in all shots is glare by the rule, but every shot has it: nothing is better than the first shot.
        val s = scene()
        val shots = listOf(shot(s, 20, 20, null), shot(s, 22, 21, null))
        for (shot in shots) for (y in 0 until height) for (x in 0 until 30) shot.set(x, y, 250, 250, 250)

        val result = GlareFusion.fuse(shots) as GlareFusion.Result.Fused

        for (y in 0 until height step 7) assertThat(result.image.red(5, y)).isEqualTo(250)
    }

    @Test
    fun a_shot_is_brought_to_the_working_size_once_so_the_full_size_one_can_go() {
        // R02-014: the caller shrinks each shot as it is decoded; a small shot is used as it is.
        val small = PixelImage.filled(400, 300, 10, 20, 30)
        assertThat(GlareFusion.working(small)).isSameInstanceAs(small)

        val large = PixelImage.filled(3500, 2000, 10, 20, 30)
        val worked = GlareFusion.working(large)
        assertThat(worked.width.toLong() * worked.height).isAtMost(6_000_000L)
        assertThat(worked.width.toFloat() / worked.height).isWithin(0.01f).of(3500f / 2000f)
    }

    @Test
    fun shots_shrunk_beforehand_fuse_the_same_as_shots_given_at_full_size() {
        val s = scene()
        val shots = listOf(shot(s, 20, 20, 120 to 90), shot(s, 23, 18, 240 to 160))

        val direct = GlareFusion.fuse(shots) as GlareFusion.Result.Fused
        val worked = GlareFusion.fuse(shots.map(GlareFusion::working)) as GlareFusion.Result.Fused

        assertThat(worked.image.rgb).isEqualTo(direct.image.rgb)
    }
}
