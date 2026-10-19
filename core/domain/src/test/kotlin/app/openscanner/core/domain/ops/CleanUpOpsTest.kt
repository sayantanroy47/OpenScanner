// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.math.abs

/** The clean-up operations on pages built to have exactly the fault each one repairs (M1 1.19-01). */
class CleanUpOpsTest {
    private fun run(op: RecipeOpHandler, image: PixelImage, vararg parameters: Pair<String, String>): PixelImage =
        op.apply(image, OpParameters(op.schema.normalise(parameters.toMap())), OpContext(false))

    private fun bar(image: PixelImage, x: Int, y: Int, w: Int, h: Int, r: Int, g: Int, b: Int) {
        for (dy in 0 until h) {
            for (dx in 0 until w) {
                if (x + dx in 0 until image.width && y + dy in 0 until image.height) image.set(x + dx, y + dy, r, g, b)
            }
        }
    }

    // ---- faded restore -----------------------------------------------------------------------------------------------

    /** Paper that darkens left to right (a shadow) with faint ink: only 28 grey levels from the paper. */
    private fun fadedPage(width: Int = 400, height: Int = 300): PixelImage {
        val image = PixelImage.filled(width, height, 0, 0, 0)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val paper = 230 - 70 * x / width
                image.set(x, y, paper, paper - 3, paper - 10)
            }
        }
        for (line in 0 until 8) {
            for (word in 0 until 6) {
                val x = 20 + word * 60
                val y = 20 + line * 32
                for (dy in 0 until 9) {
                    for (dx in 0 until 44) {
                        val paper = image.red(x + dx, y + dy)
                        image.set(x + dx, y + dy, paper - 28, paper - 31, paper - 38)
                    }
                }
            }
        }
        return image
    }

    private fun contrast(image: PixelImage): Int {
        // The grey of the ink against the grey of the paper beside it, at three places across the page.
        var total = 0
        for (word in intArrayOf(0, 2, 5)) {
            val x = 20 + word * 60
            total += image.grey(x + 20, 24) - image.grey(x + 20, 14)
        }
        return abs(total / 3)
    }

    @Test
    fun faint_ink_on_uneven_paper_comes_back_strong_and_the_paper_comes_up_even() {
        val faded = fadedPage()

        val restored = run(FadedRestoreOp(), faded)

        assertThat(contrast(faded)).isAtMost(32)
        assertThat(contrast(restored)).isAtLeast(110)
        // The shadow is gone: the paper at the left and at the right is the same white.
        assertThat(abs(restored.grey(5, 150) - restored.grey(395, 150))).isAtMost(14)
        assertThat(restored.grey(395, 150)).isAtLeast(225)
    }

    @Test
    fun colour_survives_the_restoration() {
        val page = fadedPage()
        bar(page, 300, 200, 60, 40, 150, 120, 205)
        val restored = run(FadedRestoreOp(), page)

        // A purple-blue stamp is still bluer than it is green.
        assertThat(restored.blue(330, 220)).isGreaterThan(restored.green(330, 220) + 20)
    }

    @Test
    fun a_strength_of_nothing_changes_nothing_and_a_clean_page_stays_clean() {
        val page = fadedPage()
        assertThat(run(FadedRestoreOp(), page, "strength" to "0")).isSameInstanceAs(page)

        val crisp = PixelImage.filled(200, 120, 250, 250, 250)
        bar(crisp, 20, 50, 100, 10, 10, 10, 10)
        val after = run(FadedRestoreOp(), crisp)
        assertThat(after.grey(60, 55)).isAtMost(40)
        assertThat(after.grey(10, 10)).isAtLeast(240)
    }

    // ---- colour dropout ----------------------------------------------------------------------------------------------

    private fun form(): PixelImage {
        val image = PixelImage.filled(400, 300, 248, 246, 240)
        // Red boxes, with a paler halo on each side of the line.
        for (row in 0 until 7) bar(image, 10, 20 + row * 40, 380, 1, 245, 170, 168)
        for (row in 0 until 7) bar(image, 10, 21 + row * 40, 380, 3, 215, 40, 45)
        for (row in 0 until 7) bar(image, 10, 24 + row * 40, 380, 1, 245, 170, 168)
        // Handwriting in black, across the lines.
        for (word in 0 until 8) bar(image, 20 + word * 44, 30, 30, 6, 20, 20, 24)
        for (word in 0 until 8) bar(image, 20 + word * 44, 70, 30, 6, 20, 20, 24)
        return image
    }

    @Test
    fun the_red_print_goes_and_the_black_writing_is_untouched() {
        val page = form()

        val result = run(ColorDropoutOp(), page, "color" to "red")

        // Where a red line was: paper now. The pale edge too.
        for (row in 0 until 7) {
            val y = 22 + row * 40
            assertThat(result.grey(200, y)).isAtLeast(235)
            assertThat(result.grey(200, 20 + row * 40)).isAtLeast(235)
        }
        // The writing is exactly as it was.
        for (word in 0 until 8) {
            for (dy in 0 until 6) {
                for (dx in 0 until 30) {
                    val x = 20 + word * 44 + dx
                    assertThat(result.red(x, 30 + dy)).isEqualTo(page.red(x, 30 + dy))
                }
            }
        }
    }

    @Test
    fun auto_finds_the_one_printing_colour_and_a_different_colour_is_left_when_another_is_named() {
        val page = form()
        bar(page, 300, 250, 60, 30, 40, 70, 200)

        val auto = run(ColorDropoutOp(), page)
        assertThat(auto.grey(200, 22)).isAtLeast(235)

        // Naming red leaves the blue stamp; naming blue leaves the red lines.
        val red = run(ColorDropoutOp(), page, "color" to "red")
        assertThat(red.blue(330, 265)).isGreaterThan(red.red(330, 265) + 80)
        val blue = run(ColorDropoutOp(), page, "color" to "blue")
        assertThat(blue.red(200, 22)).isGreaterThan(blue.green(200, 22) + 100)
        assertThat(blue.grey(330, 265)).isAtLeast(235)
    }

    @Test
    fun a_page_with_no_colour_on_it_is_returned_as_it_came() {
        val grey = PixelImage.filled(200, 100, 240, 240, 240)
        bar(grey, 10, 10, 100, 10, 30, 30, 30)

        assertThat(run(ColorDropoutOp(), grey)).isSameInstanceAs(grey)
    }

    @Test
    fun a_page_that_is_mostly_colour_is_a_picture_and_auto_leaves_it() {
        val photo = PixelImage.filled(200, 100, 200, 60, 60)

        assertThat(run(ColorDropoutOp(), photo)).isSameInstanceAs(photo)
    }

    // ---- grid removal ------------------------------------------------------------------------------------------------

    private fun ruledPage(): PixelImage {
        val image = PixelImage.filled(500, 360, 246, 246, 242)
        for (y in 20 until 360 step 30) bar(image, 0, y, 500, 1, 120, 125, 150)
        for (x in 20 until 500 step 40) bar(image, x, 0, 1, 360, 120, 125, 150)
        // Writing that crosses the rules: thick strokes, and one long thick bar that is not a rule.
        for (i in 0 until 6) bar(image, 70 + i * 60, 40, 5, 60, 25, 25, 30)
        bar(image, 60, 200, 380, 6, 25, 25, 30)
        return image
    }

    @Test
    fun the_rules_go_and_the_strokes_that_cross_them_stay() {
        val page = ruledPage()

        val result = run(GridRemovalOp(), page)

        // Between the strokes, on a horizontal rule and on a vertical one: paper.
        assertThat(result.grey(235, 50)).isAtLeast(235)
        assertThat(result.grey(100, 185)).isAtLeast(235)
        assertThat(result.grey(260, 300)).isAtLeast(235)
        // The strokes are intact, including where they cross a rule, and so is the thick bar.
        for (i in 0 until 6) {
            for (y in 40 until 100) assertThat(result.grey(72 + i * 60, y)).isAtMost(60)
        }
        for (x in 60 until 440) assertThat(result.grey(x, 203)).isAtMost(60)
    }

    @Test
    fun where_rules_cross_each_other_the_crossing_goes_too() {
        val page = PixelImage.filled(500, 360, 246, 246, 242)
        for (y in 30 until 360 step 60) bar(page, 0, y, 500, 2, 60, 60, 60)
        for (x in 30 until 500 step 60) bar(page, x, 0, 2, 360, 60, 60, 60)

        val result = run(GridRemovalOp(), page)

        for (cx in 150 until 500 step 120) {
            for (dx in 0 until 2) {
                for (dy in 0 until 2) {
                    assertThat(result.grey(cx + dx, 150 + dy)).isAtLeast(235)
                }
            }
        }
    }

    @Test
    fun a_page_with_no_rules_is_returned_as_it_came() {
        val page = PixelImage.filled(300, 200, 246, 246, 242)
        bar(page, 40, 40, 5, 60, 25, 25, 30)

        assertThat(run(GridRemovalOp(), page)).isSameInstanceAs(page)
    }

    // ---- normalise ---------------------------------------------------------------------------------------------------

    @Test
    fun a_small_page_in_a_big_picture_is_cropped_to_its_content_with_an_even_margin() {
        val picture = PixelImage.filled(800, 1000, 244, 242, 236)
        bar(picture, 300, 400, 200, 240, 30, 30, 36)

        val result = run(NormalizePageOp(), picture, "margin" to "0.05")

        val margin = (0.05f * 1000).toInt()
        assertThat(result.width).isAtLeast(200 + 2 * margin - 4)
        assertThat(result.width).isAtMost(200 + 2 * margin + 4)
        assertThat(result.height).isAtLeast(240 + 2 * margin - 4)
        assertThat(result.height).isAtMost(240 + 2 * margin + 4)
        // The margin is paper and the content is where the margin says it is.
        assertThat(result.grey(5, 5)).isAtLeast(235)
        assertThat(result.grey(margin + 100, margin + 100)).isAtMost(60)
    }

    @Test
    fun the_a4_option_pads_to_the_proportions_of_a_sheet_without_stretching() {
        val picture = PixelImage.filled(800, 800, 244, 242, 236)
        bar(picture, 100, 300, 600, 100, 30, 30, 36)

        val result = run(NormalizePageOp(), picture, "margin" to "0.02", "aspect" to "a4")

        assertThat(result.height.toFloat() / result.width).isWithin(0.03f).of(297f / 210f)
        // The content kept its shape: 600 x 100 still.
        val dark = (0 until result.height).count { y -> result.grey(result.width / 2, y) < 80 }
        assertThat(dark).isIn(com.google.common.collect.Range.closed(98, 102))
    }

    @Test
    fun a_blank_page_is_left_alone() {
        val blank = PixelImage.filled(200, 200, 240, 240, 240)

        assertThat(run(NormalizePageOp(), blank)).isSameInstanceAs(blank)
    }

    // ---- the eraser --------------------------------------------------------------------------------------------------

    @Test
    fun the_strokes_survive_the_text_a_recipe_keeps_them_in() {
        val strokes = listOf(BrushStroke(25, listOf(10 to 20, 30 to 40)), BrushStroke(8, listOf(500 to 500)))

        assertThat(BrushPaths.decode(BrushPaths.encode(strokes)).map { it.radius to it.points })
            .containsExactly(25 to listOf(10 to 20, 30 to 40), 8 to listOf(500 to 500)).inOrder()
    }

    @Test
    fun text_that_is_not_strokes_reads_as_none_and_one_bad_stroke_does_not_cost_the_good_ones() {
        assertThat(BrushPaths.decode("")).isEmpty()
        assertThat(BrushPaths.decode("drop table;")).isEmpty()
        assertThat(BrushPaths.decode("9999:1,2")).isEmpty()
        assertThat(BrushPaths.decode("12:1,2;oops;7:5,6").map { it.radius }).containsExactly(12, 7).inOrder()
        assertThat(BrushPaths.decode("5:" + "1,1 ".repeat(BrushPaths.MAX_LENGTH))).isEmpty()
    }

    @Test
    fun what_the_eraser_covered_becomes_paper_and_nothing_else_changes() {
        val page = PixelImage.filled(400, 300, 244, 242, 236)
        // Lines of text down the left of the page; the stain is in clear paper on the right.
        for (y in 20 until 280 step 30) bar(page, 20, y, 150, 8, 40, 40, 46)
        // A stain, and the eraser's path over it.
        for (y in 100 until 150) for (x in 200 until 260) page.set(x, y, 150, 110, 90)
        val keep = page.copy()
        val paths = BrushPaths.encode(listOf(BrushStroke(110, listOf(550 to 400, 600 to 450))))

        val result = run(InpaintOp(), page, "paths" to paths)

        // The stain is gone (a stroke wider than it passed over it), and it is paper-coloured, not a smear of its own colour.
        assertThat(abs(result.red(230, 125) - 244)).isAtMost(30)
        assertThat(abs(result.green(230, 125) - 242)).isAtMost(30)
        // Far from the stroke nothing moved.
        for (y in 0 until 300) for (x in 0 until 100) assertThat(result.red(x, y)).isEqualTo(keep.red(x, y))
    }

    @Test
    fun an_eraser_with_no_strokes_does_nothing() {
        val page = PixelImage.filled(100, 100, 240, 240, 240)

        assertThat(run(InpaintOp(), page)).isSameInstanceAs(page)
        assertThat(run(InpaintOp(), page, "paths" to "not strokes!")).isSameInstanceAs(page)
    }

    @Test
    fun a_text_parameter_that_is_too_long_or_has_the_wrong_characters_becomes_empty() {
        val param = OpParam.TextParam("t", 5, Regex("^[0-9]*$"))

        assertThat(param.normalise("12345")).isEqualTo("12345")
        assertThat(param.normalise("123456")).isEmpty()
        assertThat(param.normalise("12a")).isEmpty()
        assertThat(param.normalise(null)).isEmpty()
        assertThrows(NoSuchElementException::class.java) { OpParameters(emptyMap()).text("missing") }
    }
}
