// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import app.openscanner.core.model.RecipeOpIds
import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The blur brush's arithmetic: what it pixelates or blurs, how far, and what it leaves alone (FR-EDT-018). */
class BlurOpTest {
    private fun run(image: PixelImage, vararg parameters: Pair<String, String>): PixelImage =
        BlurOp().apply(image, OpParameters(BlurOp.SCHEMA.normalise(parameters.toMap())), OpContext(false))

    private fun stroke(radius: Int, vararg points: Pair<Int, Int>) = BrushStroke(radius, points.toList())

    private fun paths(vararg strokes: BrushStroke): String = BrushPaths.encode(strokes.toList())

    private fun all(width: Int, height: Int) = BooleanArray(width * height) { true }

    /** A 4 by 4 picture whose red is x*60 + y*10, so each 2 by 2 block has its own average. */
    private fun gradient(): PixelImage {
        val image = PixelImage.filled(4, 4, 0, 0, 0)
        for (y in 0 until 4) for (x in 0 until 4) image.set(x, y, x * 60 + y * 10, 0, 0)
        return image
    }

    /** A picture of gentle ramps in every colour, so each pixel differs from its neighbours and a change shows. */
    private fun ramp(width: Int, height: Int): PixelImage {
        val image = PixelImage.filled(width, height, 0, 0, 0)
        for (y in 0 until height) {
            for (x in 0 until width) image.set(x, y, (x * 3 + y * 2) % 256, (x * 5) % 256, (y * 7) % 256)
        }
        return image
    }

    /** A picture that is [left] on the left of column [edge] and [right] from there on, in every colour. */
    private fun step(width: Int, height: Int, edge: Int, left: Int, right: Int): PixelImage {
        val image = PixelImage.filled(width, height, left, left, left)
        for (y in 0 until height) for (x in edge until width) image.set(x, y, right, right, right)
        return image
    }

    // ---- pixelate: block averages -----------------------------------------------------------------------------------

    @Test
    fun pixelate_averages_each_block_of_covered_pixels() {
        val source = gradient()
        val out = source.copy()

        BlurOp().pixelate(source, out, all(4, 4), block = 2)

        // Block (0,0): 0, 60, 10, 70 -> 35. Block (2,0): 120, 180, 130, 190 -> 155.
        // Block (0,2): 20, 80, 30, 90 -> 55. Block (2,2): 140, 200, 150, 210 -> 175.
        for (y in 0..1) for (x in 0..1) assertThat(out.red(x, y)).isEqualTo(35)
        for (y in 0..1) for (x in 2..3) assertThat(out.red(x, y)).isEqualTo(155)
        for (y in 2..3) for (x in 0..1) assertThat(out.red(x, y)).isEqualTo(55)
        for (y in 2..3) for (x in 2..3) assertThat(out.red(x, y)).isEqualTo(175)
    }

    @Test
    fun pixelate_leaves_green_and_blue_at_their_block_average_too() {
        val source = PixelImage.filled(2, 2, 0, 0, 0)
        source.set(0, 0, 0, 40, 200)
        source.set(1, 0, 0, 40, 200)
        source.set(0, 1, 0, 40, 200)
        source.set(1, 1, 100, 0, 0)
        val out = source.copy()

        BlurOp().pixelate(source, out, all(2, 2), block = 2)

        // Green: 40, 40, 40, 0 -> 30. Blue: 200, 200, 200, 0 -> 150. Red: 0, 0, 0, 100 -> 25.
        assertThat(out.red(0, 0)).isEqualTo(25)
        assertThat(out.green(1, 1)).isEqualTo(30)
        assertThat(out.blue(0, 1)).isEqualTo(150)
    }

    @Test
    fun pixelate_averages_only_the_covered_pixels_of_a_partly_covered_block() {
        val source = gradient()
        val out = source.copy()
        // The top row of the block at the top left, and nothing else.
        val mask = BooleanArray(16)
        mask[0] = true
        mask[1] = true

        BlurOp().pixelate(source, out, mask, block = 2)

        // (0,0) and (1,0) are the average of 0 and 60; the pixels below them, not covered, keep their own values.
        assertThat(out.red(0, 0)).isEqualTo(30)
        assertThat(out.red(1, 0)).isEqualTo(30)
        assertThat(out.red(0, 1)).isEqualTo(10)
        assertThat(out.red(1, 1)).isEqualTo(70)
    }

    @Test
    fun a_block_with_no_covered_pixel_is_not_touched() {
        val source = gradient()
        val out = source.copy()
        val mask = BooleanArray(16)
        mask[10] = true // (2,2)

        BlurOp().pixelate(source, out, mask, block = 2)

        for (y in 0..1) for (x in 0..1) assertThat(out.red(x, y)).isEqualTo(source.red(x, y))
        assertThat(out.red(2, 2)).isEqualTo(source.red(2, 2))
    }

    @Test
    fun a_picture_that_is_not_a_whole_number_of_blocks_still_averages_its_edge_blocks() {
        // Five pixels wide and three high, so the last column and the last row are shorter blocks.
        val source = PixelImage.filled(5, 3, 0, 0, 0)
        for (y in 0 until 3) for (x in 0 until 5) source.set(x, y, x * 40 + y * 5, 0, 0)
        val out = source.copy()

        BlurOp().pixelate(source, out, all(5, 3), block = 2)

        // The last column is one pixel wide: (4,0) and (4,1) are 160 and 165, averaged to 162.
        assertThat(out.red(4, 0)).isEqualTo(162)
        assertThat(out.red(4, 1)).isEqualTo(162)
        // The last row is one pixel high: (0,2) and (1,2) are 10 and 50, averaged to 30.
        assertThat(out.red(0, 2)).isEqualTo(30)
        assertThat(out.red(1, 2)).isEqualTo(30)
        // The corner block is a single pixel, so it is its own average.
        assertThat(out.red(4, 2)).isEqualTo(source.red(4, 2))
    }

    @Test
    fun pixelate_in_blocks_of_one_pixel_changes_nothing() {
        val source = gradient()
        val out = source.copy()

        BlurOp().pixelate(source, out, all(4, 4), block = 1)

        assertThat(out.rgb.contentEquals(source.rgb)).isTrue()
    }

    @Test
    fun the_pixelation_block_grows_with_strength_and_is_never_below_two_pixels() {
        assertThat(BlurOp.pixelateBlock(1000, 0f)).isEqualTo(2)
        assertThat(BlurOp.pixelateBlock(1000, 0.5f)).isEqualTo(10)
        assertThat(BlurOp.pixelateBlock(1000, 1f)).isEqualTo(20)
        assertThat(BlurOp.pixelateBlock(1, 1f)).isEqualTo(2)
        assertThat(BlurOp.pixelateBlock(1000, 0.2f)).isLessThan(BlurOp.pixelateBlock(1000, 0.4f))
    }

    @Test
    fun strength_one_on_a_400_pixel_picture_pixelates_in_eight_pixel_blocks() {
        // Red is the column, so every block's average is the average of its eight columns: 3 for 0 to 7, 11 for 8 to 15.
        val image = PixelImage.filled(400, 400, 0, 0, 0)
        for (y in 0 until 400) for (x in 0 until 400) image.set(x, y, x % 256, 0, 0)
        // A stroke along the middle of the picture, wide enough to cover the rows the check reads.
        val path = paths(stroke(200, 0 to 500, 500 to 500, 1000 to 500))

        val out = run(image, "mode" to "pixelate", "strength" to "1", "paths" to path)

        assertThat(out.red(0, 200)).isEqualTo(3)
        assertThat(out.red(7, 200)).isEqualTo(3)
        assertThat(out.red(8, 200)).isEqualTo(11)
    }

    // ---- blur ---------------------------------------------------------------------------------------------------------

    @Test
    fun a_flat_area_blurs_to_the_same_colour() {
        val source = PixelImage.filled(20, 20, 120, 80, 40)
        val out = source.copy()

        BlurOp().blur(source, out, all(20, 20), radius = 3)

        assertThat(out.rgb.contentEquals(source.rgb)).isTrue()
    }

    @Test
    fun blur_softens_a_sharp_edge_inside_the_mask_and_keeps_it_in_order() {
        val source = step(20, 20, edge = 10, left = 0, right = 255)
        val out = source.copy()

        BlurOp().blur(source, out, all(20, 20), radius = 2)

        val inside = out.red(9, 5)
        assertThat(inside).isGreaterThan(0)
        assertThat(inside).isLessThan(255)
        assertThat(out.red(8, 5)).isAtMost(out.red(9, 5))
        assertThat(out.red(9, 5)).isAtMost(out.red(10, 5))
        assertThat(out.red(10, 5)).isAtMost(out.red(11, 5))
    }

    @Test
    fun blur_leaves_pixels_outside_the_mask_exactly_as_they_were() {
        val source = PixelImage.filled(20, 20, 0, 0, 0)
        for (y in 0 until 20) for (x in 0 until 20) source.set(x, y, x * 10, y * 10, 99)
        val out = source.copy()
        val mask = BooleanArray(400)
        for (y in 5..6) for (x in 5..6) mask[y * 20 + x] = true

        BlurOp().blur(source, out, mask, radius = 2)

        assertThat(out.red(0, 0)).isEqualTo(source.red(0, 0))
        assertThat(out.red(19, 19)).isEqualTo(source.red(19, 19))
        assertThat(out.red(4, 5)).isEqualTo(source.red(4, 5))
        assertThat(out.blue(7, 7)).isEqualTo(99)
    }

    @Test
    fun blur_reads_the_pixels_beside_the_mask_so_the_edge_of_the_mask_blends() {
        // Only the pixel at (10,5) is covered; its neighbours on the dark side are not, but they still count.
        val source = step(20, 20, edge = 10, left = 0, right = 255)
        val out = source.copy()
        val mask = BooleanArray(400)
        mask[5 * 20 + 10] = true

        BlurOp().blur(source, out, mask, radius = 2)

        assertThat(out.red(10, 5)).isGreaterThan(0)
        assertThat(out.red(10, 5)).isLessThan(255)
    }

    @Test
    fun a_wider_blur_reaches_further_than_a_narrower_one() {
        val source = PixelImage.filled(15, 15, 0, 0, 0)
        source.set(7, 7, 255, 255, 255)
        val narrow = source.copy()
        val wide = source.copy()

        BlurOp().blur(source, narrow, all(15, 15), radius = 1)
        BlurOp().blur(source, wide, all(15, 15), radius = 4)

        assertThat(wide.red(7, 7)).isLessThan(narrow.red(7, 7))
        assertThat(wide.red(7, 7)).isGreaterThan(0)
    }

    @Test
    fun blur_at_the_very_edge_of_a_small_picture_stays_inside_the_colours_it_read() {
        val source = PixelImage.filled(3, 3, 10, 200, 30)
        source.set(0, 0, 250, 0, 0)
        val out = source.copy()
        val mask = BooleanArray(9)
        mask[0] = true

        BlurOp().blur(source, out, mask, radius = 5)

        assertThat(out.red(0, 0)).isIn(10..250)
        assertThat(out.green(0, 0)).isIn(0..200)
    }

    @Test
    fun the_blur_reach_grows_with_strength_and_is_never_below_one_pixel() {
        assertThat(BlurOp.blurRadius(1000, 0f)).isEqualTo(1)
        assertThat(BlurOp.blurRadius(1000, 0.5f)).isEqualTo(6)
        assertThat(BlurOp.blurRadius(1000, 1f)).isEqualTo(11)
        assertThat(BlurOp.blurRadius(1, 1f)).isEqualTo(1)
    }

    // ---- the operation: modes, strength, empty and bad input ----------------------------------------------------------

    @Test
    fun a_one_pixel_picture_is_left_as_it_was_by_either_mode() {
        val image = PixelImage.filled(1, 1, 50, 60, 70)
        val s = paths(stroke(200, 0 to 0))

        assertThat(run(image, "mode" to "pixelate", "paths" to s).rgb.toList()).isEqualTo(image.rgb.toList())
        assertThat(run(image, "mode" to "blur", "paths" to s).rgb.toList()).isEqualTo(image.rgb.toList())
    }

    @Test
    fun an_operation_with_no_strokes_returns_the_same_picture() {
        val image = PixelImage.filled(10, 10, 200, 200, 200)

        assertThat(run(image, "mode" to "blur")).isSameInstanceAs(image)
        assertThat(run(image, "mode" to "pixelate", "paths" to "")).isSameInstanceAs(image)
    }

    @Test
    fun paths_that_do_not_read_as_strokes_change_nothing() {
        val image = PixelImage.filled(10, 10, 200, 200, 200)

        assertThat(run(image, "paths" to "not strokes!")).isSameInstanceAs(image)
        assertThat(run(image, "paths" to "9999:1,2")).isSameInstanceAs(image)
    }

    @Test
    fun the_operation_returns_a_new_picture_and_never_changes_the_one_it_was_given() {
        val image = ramp(40, 40)
        val before = image.rgb.copyOf()

        val out = run(image, "mode" to "pixelate", "paths" to paths(stroke(200, 500 to 500)))

        assertThat(out).isNotSameInstanceAs(image)
        assertThat(out.rgb.contentEquals(before)).isFalse()
        assertThat(image.rgb.contentEquals(before)).isTrue()
    }

    @Test
    fun a_mode_the_build_does_not_know_pixelates() {
        val image = ramp(40, 40)
        val s = paths(stroke(200, 500 to 500))

        val unknown = run(image, "mode" to "frosted", "paths" to s)
        val pixelated = run(image, "mode" to "pixelate", "paths" to s)

        assertThat(unknown.rgb.contentEquals(pixelated.rgb)).isTrue()
        assertThat(unknown.rgb.contentEquals(image.rgb)).isFalse()
    }

    @Test
    fun blur_mode_and_pixelate_mode_give_different_pictures_for_the_same_strokes() {
        val image = ramp(40, 40)
        val s = paths(stroke(200, 500 to 500))

        val pixelated = run(image, "mode" to "pixelate", "paths" to s, "strength" to "1")
        val blurred = run(image, "mode" to "blur", "paths" to s, "strength" to "1")

        assertThat(pixelated.rgb.contentEquals(blurred.rgb)).isFalse()
    }

    @Test
    fun a_strength_above_one_is_used_as_one_and_one_below_zero_as_zero() {
        val image = ramp(200, 200)
        val s = paths(stroke(200, 500 to 500))

        val full = run(image, "mode" to "pixelate", "strength" to "1", "paths" to s)
        val beyond = run(image, "mode" to "pixelate", "strength" to "7", "paths" to s)
        assertThat(beyond.rgb.contentEquals(full.rgb)).isTrue()

        val none = run(image, "mode" to "blur", "strength" to "0", "paths" to s)
        val below = run(image, "mode" to "blur", "strength" to "-3", "paths" to s)
        assertThat(below.rgb.contentEquals(none.rgb)).isTrue()
    }

    @Test
    fun a_strength_that_is_not_a_number_falls_back_to_the_default_half() {
        val schema = BlurOp.SCHEMA

        assertThat(schema.normalise(mapOf("strength" to "banana"))[BlurOp.STRENGTH]).isEqualTo("0.5")
        assertThat(schema.normalise(mapOf("strength" to "NaN"))[BlurOp.STRENGTH]).isEqualTo("0.5")
        assertThat(schema.normalise(emptyMap())[BlurOp.STRENGTH]).isEqualTo("0.5")
        assertThat(schema.normalise(mapOf("strength" to "0.25"))[BlurOp.STRENGTH]).isEqualTo("0.25")
    }

    @Test
    fun the_mode_defaults_to_pixelate_and_each_mode_has_a_stable_id() {
        assertThat(BlurMode.PIXELATE.id).isEqualTo("pixelate")
        assertThat(BlurMode.BLUR.id).isEqualTo("blur")
        assertThat(BlurMode.fromId("nothing")).isEqualTo(BlurMode.PIXELATE)
        assertThat(BlurMode.fromId("blur")).isEqualTo(BlurMode.BLUR)
        assertThat(BlurOp.SCHEMA.normalise(emptyMap())[BlurOp.MODE]).isEqualTo("pixelate")
    }

    @Test
    fun a_paths_text_longer_than_the_recipe_holds_is_read_as_no_strokes() {
        val tooLong = "5:" + "1,1 ".repeat(BrushPaths.MAX_LENGTH)

        assertThat(BlurOp.SCHEMA.normalise(mapOf("paths" to tooLong))[BlurOp.PATHS]).isEmpty()
    }

    @Test
    fun the_operation_runs_on_the_finished_picture_and_is_named_by_its_id() {
        val op = BlurOp()

        assertThat(op.stage).isEqualTo(OpStage.LATE)
        assertThat(op.schema.id).isEqualTo(RecipeOpIds.BLUR)
        assertThat(op.schema.version).isEqualTo(1)
        assertThat(op.engineVersion).isNotEmpty()
    }
}
