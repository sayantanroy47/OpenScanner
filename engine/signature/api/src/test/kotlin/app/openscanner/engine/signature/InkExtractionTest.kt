// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.signature

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.roundToInt

/**
 * The exit criterion of phase 3.4: a signature on lined paper becomes a clean transparent result. The paper is synthetic, so the
 * test knows exactly which pixels are paper, which are rule and which are ink.
 */
class InkExtractionTest {
    private val paper = SignatureBitmap.argb(255, 236, 232, 220)
    private val rule = SignatureBitmap.argb(255, 150, 170, 200)
    private val ink = SignatureBitmap.argb(255, 20, 40, 160)

    /**
     * Cream paper, three blue-grey rules two pixels thick across the whole width, and a blue pen stroke, three pixels thick, that
     * runs steeply down across all three rules and back up. The stroke is painted last, so it covers the rules where they cross.
     */
    private fun linedPaperWithSignature(): SignatureBitmap {
        val width = 240
        val height = 160
        val pixels = IntArray(width * height) { paper }
        for (ruleTop in intArrayOf(40, 80, 120)) {
            for (y in ruleTop..ruleTop + 1) for (x in 0 until width) pixels[y * width + x] = rule
        }
        paint(pixels, width, height, 30f, 30f, 50f, 130f)
        paint(pixels, width, height, 50f, 130f, 70f, 30f)
        return SignatureBitmap(width, height, pixels)
    }

    /** Paints a pen line of three-pixel width from (x0, y0) to (x1, y1) in ink. */
    private fun paint(pixels: IntArray, width: Int, height: Int, x0: Float, y0: Float, x1: Float, y1: Float) {
        val steps = 400
        for (s in 0..steps) {
            val t = s.toFloat() / steps
            val cx = x0 + (x1 - x0) * t
            val cy = y0 + (y1 - y0) * t
            for (dy in -1..1) {
                for (dx in -1..1) {
                    val x = (cx + dx).roundToInt()
                    val y = (cy + dy).roundToInt()
                    if (x in 0 until width && y in 0 until height) pixels[y * width + x] = ink
                }
            }
        }
    }

    private fun alphaOf(picture: SignatureBitmap, x: Int, y: Int): Int = picture.alphaAt(x, y)

    /** White paper of [width] by [height], with black ink wherever [inked] says. */
    private fun blackOnWhite(width: Int, height: Int, inked: (Int, Int) -> Boolean): SignatureBitmap {
        val black = SignatureBitmap.argb(255, 0, 0, 0)
        val white = SignatureBitmap.argb(255, 255, 255, 255)
        return SignatureBitmap(width, height, IntArray(width * height) { i -> if (inked(i % width, i / width)) black else white })
    }

    /** A solid word-block at columns 100 to 200, rows 100 to 135 of a 400 by 300 picture. */
    private fun signatureBlock(x: Int, y: Int): Boolean = x in 100..200 && y in 100..135

    @Test
    fun an_underline_beneath_the_signature_it_spans_is_kept() {
        // The underline is 105 px long (the ink is 101 px wide), 4 px thick, 4 rows under the ink: it is part of the signature.
        val picture = blackOnWhite(400, 300) { x, y -> signatureBlock(x, y) || (x in 100..204 && y in 140..143) }

        val cleaned = InkExtraction.extract(picture)

        assertThat(alphaOf(cleaned, 150, 141)).isEqualTo(255)
        assertThat(alphaOf(cleaned, 150, 120)).isEqualTo(255)
    }

    @Test
    fun a_ruled_line_that_runs_far_past_the_ink_is_removed_even_with_ink_above_it() {
        // The same signature, with a 3 px rule across the whole 400 px width four rows under it: the rule is a form's line, not an underline.
        val picture = blackOnWhite(400, 300) { x, y -> signatureBlock(x, y) || y in 140..142 }

        val cleaned = InkExtraction.extract(picture)

        assertThat(alphaOf(cleaned, 300, 141)).isEqualTo(0)
        assertThat(alphaOf(cleaned, 150, 141)).isEqualTo(0)
        assertThat(alphaOf(cleaned, 150, 120)).isEqualTo(255)
    }

    @Test
    fun ruled_lines_on_paper_become_transparent() {
        val cleaned = InkExtraction.extract(linedPaperWithSignature())

        // Every rule pixel far from the pen is gone: nothing of the rule survives on the right of the page.
        for (ruleTop in intArrayOf(40, 80, 120)) {
            for (y in ruleTop..ruleTop + 1) {
                for (x in 150 until 240) {
                    assertThat(alphaOf(cleaned, x, y)).isEqualTo(0)
                }
            }
        }
        // And on the left too, beyond the pen.
        for (ruleTop in intArrayOf(40, 80, 120)) {
            for (x in 0 until 20) assertThat(alphaOf(cleaned, x, ruleTop)).isEqualTo(0)
        }
    }

    @Test
    fun paper_becomes_transparent() {
        val cleaned = InkExtraction.extract(linedPaperWithSignature())
        for (y in intArrayOf(5, 20, 60, 100, 150)) {
            for (x in intArrayOf(5, 100, 230)) {
                assertThat(alphaOf(cleaned, x, y)).isEqualTo(0)
            }
        }
    }

    @Test
    fun ink_is_kept_where_the_pen_is_including_where_it_crosses_a_rule() {
        val cleaned = InkExtraction.extract(linedPaperWithSignature())
        // The middle of each steep stroke at y = 60, away from any rule: the first runs from (30, 30) to (50, 130), so at y = 60 it is at
        // x = 36, and the second runs from (50, 130) to (70, 30), so it is at x = 64.
        assertThat(alphaOf(cleaned, 36, 60)).isGreaterThan(200)
        assertThat(alphaOf(cleaned, 64, 60)).isGreaterThan(200)
        // The stroke crosses the rules at about (32, 40), (40, 80) and (48, 120). The crossing must not be cut out.
        assertThat(alphaOf(cleaned, 40, 80)).isGreaterThan(200)
        assertThat(alphaOf(cleaned, 48, 120)).isGreaterThan(200)
    }

    @Test
    fun ink_keeps_its_colour_as_blue() {
        val cleaned = InkExtraction.extract(linedPaperWithSignature())
        val colour = cleaned.colourAt(36, 60)
        val red = (colour shr 16) and 0xFF
        val blue = colour and 0xFF
        assertThat(blue).isGreaterThan(red + 100)
    }

    @Test
    fun the_kept_ink_is_a_small_fraction_of_the_picture() {
        val cleaned = InkExtraction.extract(linedPaperWithSignature())
        val inked = (0 until cleaned.width * cleaned.height).count { cleaned.argb[it] ushr 24 >= 40 }
        // The pen is about 3 px wide and 150 px long; the page is 240 x 160. Anything near the page size means rules survived.
        assertThat(inked).isLessThan(1200)
        assertThat(inked).isGreaterThan(200)
    }

    @Test
    fun cropping_the_result_keeps_only_the_signature() {
        val cropped = InkExtraction.extractAndCrop(linedPaperWithSignature())
        assertThat(cropped).isNotNull()
        // The signature spans x 28..72 and y 28..132; the crop adds the default 4 px margin.
        assertThat(cropped!!.width).isLessThan(60)
        assertThat(cropped.height).isLessThan(120)
        assertThat(cropped.alphaAt(0, 0)).isEqualTo(0)
    }

    @Test
    fun a_picture_of_only_paper_and_rules_has_no_signature() {
        val width = 240
        val height = 160
        val pixels = IntArray(width * height) { paper }
        for (ruleTop in intArrayOf(40, 80, 120)) {
            for (y in ruleTop..ruleTop + 1) for (x in 0 until width) pixels[y * width + x] = rule
        }
        val cropped = InkExtraction.extractAndCrop(SignatureBitmap(width, height, pixels))
        assertThat(cropped).isNull()
    }

    @Test
    fun a_flat_grey_picture_is_treated_as_paper_under_uneven_light() {
        // A shadow falls across the left half: the paper is darker there, and the estimate follows it, so nothing turns to ink.
        val width = 120
        val height = 80
        val pixels = IntArray(width * height) { i ->
            val x = i % width
            val level = if (x < 60) 150 else 240
            SignatureBitmap.argb(255, level, level, level)
        }
        val cleaned = InkExtraction.extract(SignatureBitmap(width, height, pixels))
        assertThat(cleaned.isBlank()).isTrue()
    }

    @Test
    fun options_reject_inconsistent_levels() {
        val failure = runCatching { InkOptions(paperLevel = 100, solidInkLevel = 120) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun output_has_the_same_size_as_the_input() {
        val source = linedPaperWithSignature()
        val cleaned = InkExtraction.extract(source)
        assertThat(cleaned.width).isEqualTo(source.width)
        assertThat(cleaned.height).isEqualTo(source.height)
    }

    @Test
    fun a_large_photo_keeps_the_ink_and_drops_the_rules_as_a_small_one_does() {
        // 1200 by 900 points of paper with one rule and a pen line: the byte planes must give the same answer at this size (X3-021).
        val width = 1200
        val height = 900
        val pixels = IntArray(width * height) { paper }
        for (y in 400..401) for (x in 0 until width) pixels[y * width + x] = rule
        paint(pixels, width, height, 200f, 200f, 260f, 700f)
        val cleaned = InkExtraction.extract(SignatureBitmap(width, height, pixels))
        assertThat(cleaned.alphaAt(900, 400)).isEqualTo(0)
        assertThat(cleaned.alphaAt(212, 300)).isGreaterThan(128)
    }
}
