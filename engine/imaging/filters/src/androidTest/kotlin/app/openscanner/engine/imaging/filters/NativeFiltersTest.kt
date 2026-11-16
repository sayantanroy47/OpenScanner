// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.filters

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * What each page filter promises, on pages whose right answer is known (M1 plan 1.6-01, 1.6-02).
 *
 * The pages are synthetic and exact: a sheet of paper, text-like lines, and a lighting gradient laid over them. A
 * filter is judged on a measurable property of the result, never on "looks right": the shadow remover on how flat the
 * paper becomes, the binariser on there being only two values and the lines being black, the white balance on a
 * tinted sheet coming out neutral.
 */
@RunWith(AndroidJUnit4::class)
class NativeFiltersTest {
    private val width = 400
    private val height = 300

    /** Paper of [paper] colour, with a ruled block of ink lines, lit by a left-to-right gradient of [shade] to 1. */
    private fun page(paper: Int = Color.rgb(235, 235, 235), shade: Float = 1f, ink: Boolean = true): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val onInk = ink && y % 12 in 0..2 && x in 40..360 && y in 40..260
                val base = if (onInk) Color.rgb(35, 35, 35) else paper
                val light = shade + (1f - shade) * x / width
                bitmap.setPixel(
                    x,
                    y,
                    Color.rgb(
                        (Color.red(base) * light).toInt(),
                        (Color.green(base) * light).toInt(),
                        (Color.blue(base) * light).toInt(),
                    ),
                )
            }
        }
        return bitmap
    }

    private fun luma(pixel: Int) = (77 * Color.red(pixel) + 150 * Color.green(pixel) + 29 * Color.blue(pixel)) shr 8

    /** The mean brightness of a column of pure paper (no ink rows), for judging lighting. */
    private fun paperAt(bitmap: Bitmap, x: Int): Float =
        (0 until 30).map { luma(bitmap.getPixel(x, it)) }.average().toFloat()

    @Test
    fun gray_makes_every_channel_the_brightness() {
        val bitmap = page(paper = Color.rgb(200, 120, 60))
        NativeFilters.gray(bitmap)
        val p = bitmap.getPixel(10, 10)
        assertEquals(Color.red(p), Color.green(p))
        assertEquals(Color.green(p), Color.blue(p))
    }

    @Test
    fun white_balance_turns_tinted_paper_neutral() {
        // A warm light's cast: the brightest channel is under a quarter above the dimmest, which is corrected in full. (The paper
        // used to be 250, 235, 190 here; that is past where the correction starts to fade, see the next test.)
        val bitmap = page(paper = Color.rgb(250, 238, 212))
        NativeFilters.whiteBalance(bitmap)
        val p = bitmap.getPixel(10, 10)
        val seen = "red ${Color.red(p)} green ${Color.green(p)} blue ${Color.blue(p)}"
        assertTrue(seen, Color.red(p) > 245)
        assertTrue(seen, abs(Color.red(p) - Color.blue(p)) < 12)
        assertTrue(seen, abs(Color.red(p) - Color.green(p)) < 12)
    }

    @Test
    fun white_balance_keeps_the_colour_of_coloured_paper() {
        // A yellow form is the document's own colour, not a cast: with the brightest channel half as bright again as the dimmest,
        // nothing is corrected, and between a quarter and a half the correction fades (250, 235, 190 is corrected by about 3/4).
        val yellow = page(paper = Color.rgb(250, 225, 160))
        NativeFilters.whiteBalance(yellow)
        val kept = yellow.getPixel(10, 10)
        assertEquals(160f, Color.blue(kept).toFloat(), 2f)

        val cream = page(paper = Color.rgb(250, 235, 190))
        NativeFilters.whiteBalance(cream)
        val part = cream.getPixel(10, 10)
        val seen = "red ${Color.red(part)} green ${Color.green(part)} blue ${Color.blue(part)}"
        assertTrue(seen, Color.blue(part) in 225..242)
        assertTrue(seen, Color.red(part) > 245)
    }

    @Test
    fun white_balance_leaves_a_dark_page_alone() {
        val bitmap = page(paper = Color.rgb(60, 60, 60), ink = false)
        NativeFilters.whiteBalance(bitmap)
        assertEquals(60f, Color.red(bitmap.getPixel(10, 10)).toFloat(), 2f)
    }

    @Test
    fun shadow_removal_flattens_a_page_lit_from_one_side() {
        val bitmap = page(shade = 0.45f)
        val spreadBefore = paperAt(bitmap, 380) - paperAt(bitmap, 20)
        NativeFilters.removeShadows(bitmap)
        val spreadAfter = abs(paperAt(bitmap, 380) - paperAt(bitmap, 20))
        assertTrue("lighting spread went from $spreadBefore to $spreadAfter", spreadAfter < spreadBefore / 3f)
    }

    @Test
    fun shadow_removal_keeps_the_ink() {
        val bitmap = page(shade = 0.5f)
        NativeFilters.removeShadows(bitmap)
        // A pixel on an ink line (rows 48-50) in the shaded half is still much darker than the paper beside it.
        val ink = luma(bitmap.getPixel(100, 49))
        val paper = luma(bitmap.getPixel(100, 41))
        assertTrue("ink $ink vs paper $paper", ink < paper - 90)
    }

    @Test
    fun whiten_takes_grey_paper_to_white_and_keeps_ink_dark() {
        val bitmap = page(paper = Color.rgb(205, 205, 205))
        NativeFilters.whiten(bitmap)
        assertTrue("paper ${luma(bitmap.getPixel(10, 10))}", luma(bitmap.getPixel(10, 10)) >= 250)
        assertTrue("ink ${luma(bitmap.getPixel(100, 49))}", luma(bitmap.getPixel(100, 49)) < 60)
    }

    @Test
    fun whiten_does_not_amplify_the_colour_of_ink() {
        // Mid-tone coloured ink (luminance about 120) on white paper, with a thin black rule so the page's black point is
        // true black. The levels stretch must keep the ink's colour as an offset from its luminance; pushing each channel
        // through the curve on its own multiplied the chroma by about 1.2 here (60 to 74).
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val onInk = y % 12 in 0..2 && x in 40..360
                val pixel = when {
                    x < 8 -> Color.BLACK
                    onInk -> Color.rgb(150, 110, 90)
                    else -> Color.rgb(230, 230, 230)
                }
                bitmap.setPixel(x, y, pixel)
            }
        }
        val spreadBefore = 150 - 90
        NativeFilters.whiten(bitmap)
        val p = bitmap.getPixel(100, 1)
        val spreadAfter = maxOf(Color.red(p), Color.green(p), Color.blue(p)) - minOf(Color.red(p), Color.green(p), Color.blue(p))
        assertTrue("ink colour spread went from $spreadBefore to $spreadAfter", spreadAfter <= spreadBefore + 4)
    }

    @Test
    fun whiten_takes_a_sparse_page_to_white_without_crushing_its_mark() {
        // Grey paper with one light mark (a stamp) on under 1 % of it. The darkest 1.5 % of this page is paper, and a black
        // point there left the page grey (200) and untouched; capped at half the paper, the paper goes white and the mark
        // stays a mid-tone (99 in the host harness) instead of turning black.
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(200, 200, 200))
        for (y in 100 until 110) for (x in 100 until 212) bitmap.setPixel(x, y, Color.rgb(150, 150, 150))
        NativeFilters.whiten(bitmap)
        assertTrue("paper ${luma(bitmap.getPixel(10, 10))}", luma(bitmap.getPixel(10, 10)) >= 250)
        val mark = luma(bitmap.getPixel(150, 105))
        assertTrue("mark $mark", mark in 60..170)
    }

    /** A red cover (SH2, D5-019): red (230, 40, 40) edge to edge, a white title band and black text lines. */
    private fun redCover(): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.rgb(230, 40, 40))
        for (y in 20 until 60) for (x in 40 until 360) setPixel(x, y, Color.rgb(245, 245, 245))
        for (y in 100 until 260) if ((y - 100) % 12 < 3) for (x in 40 until 360) setPixel(x, y, Color.rgb(20, 20, 20))
    }

    @Test
    fun whiten_keeps_a_red_cover_red() {
        // The cover's common bright tone is the red itself. Stretched to white by its luminance, the red clipped and the rest
        // rose to pink (255, 198, 198 on the host build); a page whose paper is a strong colour is left as it is.
        val bitmap = redCover()
        NativeFilters.whiten(bitmap)
        val p = bitmap.getPixel(20, 150)
        val seen = "${Color.red(p)} ${Color.green(p)} ${Color.blue(p)}"
        assertTrue(seen, Color.red(p) >= 200 && Color.green(p) <= 60 && Color.blue(p) <= 60)
    }

    @Test
    fun shadow_removal_does_not_take_a_red_cover_for_shade() {
        // By luminance (about 90) the red read as a deep shadow under the white band's paper and was lifted into (255, 73, 73);
        // by its brightest channel it is lit like the paper (host build: 244, 42, 42).
        val bitmap = redCover()
        NativeFilters.removeShadows(bitmap)
        val p = bitmap.getPixel(20, 150)
        val seen = "${Color.red(p)} ${Color.green(p)} ${Color.blue(p)}"
        assertTrue(seen, Color.green(p) <= 50 && Color.blue(p) <= 50)
    }

    @Test
    fun whiten_does_not_darken_a_coloured_panel() {
        // A teal panel (60, 170, 180) on white paper with a black rule. The ink gamma took it to (40, 150, 160); a clearly
        // coloured pixel is stretched linearly instead and is no darker than it was (host build: 74, 184, 194).
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(235, 235, 235))
        for (y in 0 until height) for (x in 0 until 8) bitmap.setPixel(x, y, Color.BLACK)
        for (y in 100 until 200) for (x in 100 until 300) bitmap.setPixel(x, y, Color.rgb(60, 170, 180))
        NativeFilters.whiten(bitmap)
        assertTrue("paper ${luma(bitmap.getPixel(50, 50))}", luma(bitmap.getPixel(50, 50)) >= 250)
        val panel = bitmap.getPixel(200, 150)
        assertTrue("panel ${luma(panel)}", luma(panel) >= luma(Color.rgb(60, 170, 180)))
    }

    @Test
    fun unsharp_raises_contrast_across_an_edge() {
        val bitmap = page(paper = Color.rgb(200, 200, 200))
        val before = luma(bitmap.getPixel(100, 41)) - luma(bitmap.getPixel(100, 49))
        NativeFilters.unsharp(bitmap, amount = 1.2f, radius = 2)
        val after = luma(bitmap.getPixel(100, 41)) - luma(bitmap.getPixel(100, 49))
        assertTrue("edge contrast $before -> $after", after >= before)
    }

    @Test
    fun binarize_produces_only_black_and_white_and_the_ink_is_black() {
        val bitmap = page(shade = 0.55f)
        NativeFilters.binarize(bitmap, NativeFilters.windowFor(width, height))
        var other = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val v = Color.red(bitmap.getPixel(x, y))
                if (v != 0 && v != 255) other++
            }
        }
        assertEquals("pixels that are neither black nor white", 0, other)
        assertEquals("ink", 0, Color.red(bitmap.getPixel(100, 49)))
    }

    @Test
    fun binarize_keeps_the_dark_corner_of_a_shadowed_page_white() {
        // The page is dim on the left. One global threshold at mid-grey would turn that paper black; a local
        // threshold follows the lighting.
        val bitmap = page(shade = 0.45f)
        NativeFilters.binarize(bitmap, NativeFilters.windowFor(width, height))
        assertEquals("paper in the shaded corner", 255, Color.red(bitmap.getPixel(15, 15)))
    }

    @Test
    fun binarize_does_not_blacken_a_narrow_shadow() {
        // A finger's shadow across the page: a soft dark band, narrower than the lighting estimate can follow. Measured on the
        // host harness, 11 % of the paper under it came out black before and 3.6 % now.
        val bitmap = page()
        for (y in 0 until height) {
            for (x in 0 until width) {
                val light = 1f - 0.6f * kotlin.math.exp(-((x - 200f) / 10f).let { it * it })
                val p = bitmap.getPixel(x, y)
                bitmap.setPixel(
                    x,
                    y,
                    Color.rgb((Color.red(p) * light).toInt(), (Color.green(p) * light).toInt(), (Color.blue(p) * light).toInt()),
                )
            }
        }
        NativeFilters.binarize(bitmap, NativeFilters.windowFor(width, height))
        var black = 0
        var paper = 0
        for (y in 0 until height) {
            val inkRow = y % 12 in 0..2 && y in 40..260
            if (inkRow) continue
            for (x in 150 until 250) {
                paper++
                if (Color.red(bitmap.getPixel(x, y)) == 0) black++
            }
        }
        assertTrue("$black of $paper paper pixels under the shadow went black", black < paper * 6 / 100)
        assertEquals("ink", 0, Color.red(bitmap.getPixel(100, 49)))
    }

    @Test
    fun binarize_does_not_turn_blank_paper_into_speckle() {
        val bitmap = page(ink = false)
        NativeFilters.binarize(bitmap, NativeFilters.windowFor(width, height))
        var black = 0
        for (y in 0 until height) for (x in 0 until width) if (Color.red(bitmap.getPixel(x, y)) == 0) black++
        assertTrue("$black black pixels on blank paper", black < width * height / 100)
    }

    /**
     * Grey paper (200) with, across rows 10-109, a camera-blurred bold stroke at x 17-30, two strokes 1.5 px apart at x 57-70 and a
     * faint hairline at x 97-103 (a furigana stroke, 60 % ink before the blur): small dense print as a 300 dpi scan sees it (R4 F2).
     */
    private fun smallPrint(): Bitmap {
        val profile = IntArray(160) { 200 }
        intArrayOf(196, 182, 148, 102, 68, 54, 50, 50, 54, 68, 102, 148, 182, 196).copyInto(profile, 17)
        intArrayOf(196, 182, 148, 105, 83, 95, 114, 109, 92, 95, 127, 165, 189, 198).copyInto(profile, 57)
        intArrayOf(198, 192, 179, 172, 179, 192, 198).copyInto(profile, 97)
        return Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until 120) {
                for (x in 0 until 160) {
                    val v = if (y in 10..109) profile[x] else 200
                    setPixel(x, y, Color.rgb(v, v, v))
                }
            }
        }
    }

    @Test
    fun soft_black_and_white_keeps_a_faint_hairline_beside_bold_ink() {
        // The window of an A4 page at 300 dpi. Before the unsharp step the hairline (172 on paper 200, ink at 50 nearby) was
        // paper-white end to end (host harness); now its centre is black, and the gap between the close strokes stays open.
        val bitmap = smallPrint()
        NativeFilters.binarizeSoft(bitmap, 85)
        assertTrue("hairline ${Color.red(bitmap.getPixel(100, 60))}", Color.red(bitmap.getPixel(100, 60)) < 64)
        assertEquals("bold stroke", 0, Color.red(bitmap.getPixel(24, 60)))
        assertEquals("gap between the close strokes", 255, Color.red(bitmap.getPixel(63, 60)))
        assertEquals("paper", 255, Color.red(bitmap.getPixel(140, 60)))
    }

    @Test
    fun soft_black_and_white_does_not_sharpen_paper_grain_into_speckle() {
        val bitmap = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888)
        for (y in 0 until 120) {
            for (x in 0 until 160) {
                val v = 200 + (x * 31 + y * 17) % 13 - 6
                bitmap.setPixel(x, y, Color.rgb(v, v, v))
            }
        }
        NativeFilters.binarizeSoft(bitmap, 85)
        var marked = 0
        for (y in 0 until 120) for (x in 0 until 160) if (Color.red(bitmap.getPixel(x, y)) < 255) marked++
        assertEquals("grain pixels not white", 0, marked)
    }

    @Test
    fun saturate_zero_is_grey_and_two_is_more_vivid() {
        val grey = page(paper = Color.rgb(220, 160, 100))
        NativeFilters.saturate(grey, 0f)
        val g = grey.getPixel(10, 10)
        assertTrue(abs(Color.red(g) - Color.blue(g)) <= 2)

        val vivid = page(paper = Color.rgb(220, 160, 100))
        val before = Color.red(vivid.getPixel(10, 10)) - Color.blue(vivid.getPixel(10, 10))
        NativeFilters.saturate(vivid, 2f)
        val after = Color.red(vivid.getPixel(10, 10)) - Color.blue(vivid.getPixel(10, 10))
        assertTrue("$before -> $after", after > before)
    }

    @Test
    fun a_bitmap_that_cannot_be_edited_is_refused_with_a_reason() {
        val immutable = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, false)
        val failure = runCatching { NativeFilters.gray(immutable) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        val wrongConfig = Bitmap.createBitmap(10, 10, Bitmap.Config.RGB_565)
        assertTrue(runCatching { NativeFilters.gray(wrongConfig) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun the_shadow_models_input_is_the_mean_of_each_cell_as_three_planes() {
        // SH1: the page squashed to a square, each cell the mean of the pixels it covers (tools/train/shadow_light/light.py).
        val bitmap = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888)
        bitmap.setPixel(0, 0, Color.rgb(255, 0, 0))
        bitmap.setPixel(1, 0, Color.rgb(0, 0, 0))
        bitmap.setPixel(0, 1, Color.rgb(255, 0, 0))
        bitmap.setPixel(1, 1, Color.rgb(0, 0, 0))
        for (x in 2..3) for (y in 0..1) bitmap.setPixel(x, y, Color.rgb(0, 102, 204))
        val map = NativeFilters.lightingInput(bitmap, 2)
        // Cells are 2 x 1 pixels: [red, black] -> R 0.5; [blue-ish, blue-ish] -> G 0.4, B 0.8.
        val expected = floatArrayOf(0.5f, 0f, 0.5f, 0f, 0f, 0.4f, 0f, 0.4f, 0f, 0.8f, 0f, 0.8f)
        expected.forEachIndexed { i, v -> assertEquals("value $i", v, map[i], 1e-6f) }
        assertTrue(runCatching { NativeFilters.lightingInput(bitmap, 1) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun relight_lifts_by_the_lighting_caps_the_lift_and_reads_a_broken_value_as_fully_lit() {
        val size = 4
        fun relit(value: Float, strength: Float = 1f): Int {
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.rgb(50, 100, 20))
            NativeFilters.relight(bitmap, FloatArray(3 * size * size) { value }, size, strength)
            return bitmap.getPixel(3, 3)
        }
        // Luminance 75.9 doubles; a clearly coloured pixel's colour is lifted at most 1.8x (the classic pass's own limit).
        // Values from tools/train/shadow_light (the host build of filters.cpp and its Python mirror agree on them).
        assertEquals(Color.rgb(105, 195, 51), relit(0.5f))
        assertEquals(Color.rgb(75, 150, 30), relit(0.5f, strength = 0.5f))
        assertEquals(Color.rgb(50, 100, 20), relit(1f))
        assertEquals(Color.rgb(255, 255, 203), relit(0.01f)) // the floor: at most a 4x lift
        assertEquals(Color.rgb(50, 100, 20), relit(Float.NaN))
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        assertTrue(runCatching { NativeFilters.relight(bitmap, FloatArray(5), size) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun a_relit_shadow_takes_the_papers_colour_and_not_its_own_tint() {
        // SH1 round 2: a bluish shadow (64, 69, 82) beside lit paper (230, 228, 225). Divided per channel or lifted with its
        // colour, the shadow came out as a blue patch; it must come out as the paper.
        val bitmap = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888)
        for (y in 0 until 120) {
            for (x in 0 until 160) {
                bitmap.setPixel(x, y, if (x < 80) Color.rgb(64, 69, 82) else Color.rgb(230, 228, 225))
            }
        }
        val size = 8
        NativeFilters.relight(bitmap, FloatArray(3 * size * size) { i -> if (i % size < size / 2) 0.3f else 1f }, size)
        val shadow = bitmap.getPixel(20, 60)
        val paper = bitmap.getPixel(140, 60)
        assertEquals(Color.rgb(230, 228, 225), paper)
        // Host build: (230, 230, 231).
        val seen = "${Color.red(shadow)} ${Color.green(shadow)} ${Color.blue(shadow)}"
        assertTrue(seen, abs(Color.blue(shadow) - Color.red(shadow)) <= 4)
        assertTrue(abs(luma(shadow) - luma(paper)) <= 4)
    }

    @Test
    fun after_a_relight_the_classic_pass_lifts_nothing_above_the_paper() {
        // Next to a large dark block the classic pass's blurred background dips and lifted the paper beside it into a rim
        // (218 on 200 paper); after a relight it must not.
        fun sheet(): Bitmap = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(200, 200, 200))
            for (y in 40 until 80) for (x in 40 until 120) setPixel(x, y, Color.rgb(30, 30, 60))
        }
        val classic = sheet().also { NativeFilters.removeShadows(it) }
        val capped = sheet().also { NativeFilters.removeShadows(it, afterRelight = true) }
        assertTrue(luma(classic.getPixel(36, 60)) > 205)
        assertEquals(Color.rgb(200, 200, 200), capped.getPixel(36, 60))
        assertEquals(Color.rgb(200, 200, 200), capped.getPixel(5, 5))
    }

    @Test
    fun relight_lifts_only_where_the_lighting_is_low() {
        // A map dark on its left half: the left of the page is lifted, the right is left alone.
        val bitmap = page(ink = false)
        val size = 8
        val map = FloatArray(3 * size * size) { i -> if (i % size < size / 2) 0.5f else 1f }
        val right = paperAt(bitmap, width - 5)
        NativeFilters.relight(bitmap, map, size)
        assertEquals(right, paperAt(bitmap, width - 5), 1f)
        assertTrue(paperAt(bitmap, 5) > 1.8f * 235 / 2)
    }

    @Test
    fun a_full_size_page_filters_in_a_sensible_time() {
        val big = Bitmap.createBitmap(2480, 3508, Bitmap.Config.ARGB_8888)
        big.eraseColor(Color.rgb(230, 230, 230))
        val start = System.nanoTime()
        NativeFilters.removeShadows(big)
        NativeFilters.whiten(big)
        NativeFilters.unsharp(big, 0.6f, 1)
        val millis = (System.nanoTime() - start) / 1_000_000
        // A generous ceiling for an emulator: the point is that this is not minutes, not that it meets a budget.
        assertTrue("three filters on an A4 at 300 dpi took $millis ms", millis < 30_000)
    }
}
