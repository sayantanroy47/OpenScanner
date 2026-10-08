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
        val bitmap = page(paper = Color.rgb(250, 235, 190))
        NativeFilters.whiteBalance(bitmap)
        val p = bitmap.getPixel(10, 10)
        assertTrue("red ${Color.red(p)} green ${Color.green(p)} blue ${Color.blue(p)}", Color.red(p) > 245)
        assertTrue(abs(Color.red(p) - Color.blue(p)) < 12)
        assertTrue(abs(Color.red(p) - Color.green(p)) < 12)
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
    fun whiten_leaves_a_page_with_no_contrast_alone() {
        val bitmap = page(paper = Color.rgb(140, 140, 140), ink = false)
        NativeFilters.whiten(bitmap)
        assertEquals(140f, luma(bitmap.getPixel(50, 50)).toFloat(), 2f)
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
    fun binarize_does_not_turn_blank_paper_into_speckle() {
        val bitmap = page(ink = false)
        NativeFilters.binarize(bitmap, NativeFilters.windowFor(width, height))
        var black = 0
        for (y in 0 until height) for (x in 0 until width) if (Color.red(bitmap.getPixel(x, y)) == 0) black++
        assertTrue("$black black pixels on blank paper", black < width * height / 100)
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
