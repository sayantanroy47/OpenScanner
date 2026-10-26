// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs

/**
 * Taking the thumb out of a page (M1 1.17-04): a page with text, and a skin-coloured oval put where a thumb would be.
 * The text must be exactly as it was, and the oval must be paper.
 */
class FingerRemovalOpTest {
    private val width = 400
    private val height = 560
    private val paper = intArrayOf(236, 232, 220)
    private val skin = intArrayOf(224, 172, 140)
    private val ink = intArrayOf(40, 40, 50)

    private fun page(): PixelImage {
        val image = PixelImage.filled(width, height, paper[0], paper[1], paper[2])
        // Lines of text well inside the margins: from x = 90 on, so a thumb in the margin does not reach them.
        for (line in 0 until 14) {
            val y = 60 + line * 32
            for (x in 90 until width - 40) {
                if ((x / 11 + line) % 4 == 0) continue
                for (dy in 0 until 8) image.set(x, y + dy, ink[0], ink[1], ink[2])
            }
        }
        return image
    }

    private fun oval(image: PixelImage, cx: Int, cy: Int, rx: Int, ry: Int, colour: IntArray = skin): Int {
        var count = 0
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val dx = (x - cx) / rx.toDouble()
                val dy = (y - cy) / ry.toDouble()
                if (dx * dx + dy * dy <= 1.0) {
                    // A little shading, as a real thumb has, without leaving the skin box.
                    val shade = ((dx * dx + dy * dy) * 12).toInt()
                    image.set(x, y, colour[0] - shade, colour[1] - shade, colour[2] - shade)
                    count++
                }
            }
        }
        return count
    }

    private fun isSkin(image: PixelImage, x: Int, y: Int): Boolean {
        val r = image.red(x, y)
        val g = image.green(x, y)
        val b = image.blue(x, y)
        val cb = 128 + ((-169 * r - 331 * g + 500 * b) shr 10)
        val cr = 128 + ((500 * r - 419 * g - 81 * b) shr 10)
        return cb in 77..127 && cr in 133..173
    }

    private fun op(image: PixelImage, sensitivity: Float = 0.6f, margin: Float = 0.18f): PixelImage =
        FingerRemovalOp().apply(
            image,
            OpParameters(
                FingerRemovalOp.SCHEMA.normalise(mapOf("sensitivity" to "$sensitivity", "margin" to "$margin")),
            ),
            OpContext(false),
        )

    @Test
    fun a_thumb_in_the_margin_is_painted_over_with_paper() {
        val image = page()
        oval(image, cx = 6, cy = 300, rx = 60, ry = 100)
        assertThat((0 until width).any { isSkin(image, it, 300) }).isTrue()

        val result = op(image)

        for (y in 200..400) {
            for (x in 0..70) assertThat(isSkin(result, x, y)).isFalse()
        }
        // Where the thumb was, the picture is now paper, to within the shading of a paper's own gradient.
        for ((x, y) in listOf(10 to 300, 30 to 260, 50 to 340, 5 to 220)) {
            for (c in 0 until 3) {
                val value = listOf(result.red(x, y), result.green(x, y), result.blue(x, y))[c]
                assertThat(abs(value - paper[c])).isLessThan(22)
            }
        }
    }

    @Test
    fun the_text_of_the_page_is_exactly_as_it_was() {
        val image = page()
        val before = image.copy()
        oval(image, cx = 6, cy = 300, rx = 60, ry = 100)

        val result = op(image)

        // Every pixel at x >= 90 is the page's own: the text and the paper around it, untouched.
        for (y in 0 until height) {
            for (x in 90 until width) {
                assertThat(result.red(x, y)).isEqualTo(before.red(x, y))
                assertThat(result.green(x, y)).isEqualTo(before.green(x, y))
                assertThat(result.blue(x, y)).isEqualTo(before.blue(x, y))
            }
        }
    }

    @Test
    fun a_cream_sheet_running_off_the_edge_is_paper_and_is_not_painted_over() {
        // Cream paper sits inside the skin box at the default sensitivity, but with too little colour to be a thumb.
        val image = page()
        oval(image, cx = 6, cy = 300, rx = 60, ry = 100, colour = intArrayOf(250, 240, 210))

        assertThat(op(image)).isSameInstanceAs(image)
    }

    @Test
    fun a_skin_coloured_shape_in_the_middle_of_the_page_is_a_picture_and_stays() {
        val image = page()
        oval(image, cx = 200, cy = 280, rx = 50, ry = 70)

        val result = op(image)

        assertThat(result).isSameInstanceAs(image)
    }

    @Test
    fun a_speck_is_not_a_finger() {
        val image = page()
        oval(image, cx = 4, cy = 100, rx = 4, ry = 4)

        assertThat(op(image)).isSameInstanceAs(image)
    }

    @Test
    fun a_page_with_no_skin_on_it_is_returned_as_it_came() {
        val image = page()

        assertThat(op(image)).isSameInstanceAs(image)
    }

    @Test
    fun a_thumb_at_the_bottom_edge_is_found_too_and_two_thumbs_both_go() {
        val image = page()
        oval(image, cx = 200, cy = 556, rx = 70, ry = 50)
        oval(image, cx = 396, cy = 150, rx = 50, ry = 80)

        val result = op(image)

        for (x in 140..260) assertThat(isSkin(result, x, 545)).isFalse()
        for (y in 100..200) assertThat(isSkin(result, 392, y)).isFalse()
    }

    @Test
    fun a_hole_with_no_paper_around_it_does_not_crash_and_is_filled_with_something() {
        // A picture that is nothing but thumb: no known pixel to learn the paper from.
        val image = PixelImage.filled(120, 120, skin[0], skin[1], skin[2])

        val result = op(image)

        assertThat(result.width).isEqualTo(120)
    }

    @Test
    fun push_pull_carries_a_gradient_across_a_hole() {
        // A paper that darkens from left to right, with a hole in the middle: the fill follows the gradient.
        val image = PixelImage(100, 40, ByteArray(100 * 40 * 3))
        for (y in 0 until 40) for (x in 0 until 100) image.set(x, y, 250 - x, 250 - x, 250 - x)
        val hole = BooleanArray(100 * 40) { i -> i % 100 in 40..59 && i / 100 in 10..29 }

        val filled = PushPullFill.fill(image, hole)

        // Left of the hole is brighter than right of it, and the middle is in between.
        assertThat(filled.red(41, 20)).isGreaterThan(filled.red(58, 20))
        assertThat(filled.red(50, 20)).isIn(com.google.common.collect.Range.closed(190, 215))
    }

    @Test
    fun a_hole_across_most_of_a_large_page_is_filled_with_the_paper_around_it() {
        // Big enough that the fill works on a shrunk copy of the window, which is what keeps a whole page within memory.
        val side = 1200
        val image = PixelImage.filled(side, side, paper[0], paper[1], paper[2])
        val hole = BooleanArray(side * side) { i -> i % side in 100..1099 && i / side in 100..1099 }

        val filled = PushPullFill.fill(image, hole)

        for ((x, y) in listOf(100 to 100, 600 to 600, 1099 to 1099, 300 to 900)) {
            assertThat(abs(filled.red(x, y) - paper[0])).isLessThan(4)
            assertThat(abs(filled.blue(x, y) - paper[2])).isLessThan(4)
        }
        // Outside the hole nothing changes.
        assertThat(filled.red(50, 50)).isEqualTo(paper[0])
    }
}
