// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.model.QualityFlag
import app.openscanner.engine.imaging.LumaImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageQualityTest {
    private val w = 400
    private val h = 300
    private val page = Quad(Point(0.1f, 0.1f), Point(0.9f, 0.1f), Point(0.9f, 0.9f), Point(0.1f, 0.9f))

    /** A page of printed lines on a dark desk; [softness] box-blurs it to simulate movement or defocus. */
    private fun printedPage(softness: Int = 0, glare: Boolean = false): LumaImage {
        var pixels = IntArray(w * h) { index ->
            val x = index % w
            val y = index / w
            val onPage = x in 40..360 && y in 30..270
            when {
                !onPage -> 60
                y % 6 < 2 && (x / 4) % 3 != 0 -> 25
                else -> 205
            }
        }
        repeat(softness) { pixels = boxBlur(pixels) }
        if (glare) {
            for (y in 60..140) for (x in 60..180) pixels[y * w + x] = 255
        }
        return LumaImage(w, h, ByteArray(w * h) { pixels[it].toByte() })
    }

    private fun boxBlur(src: IntArray): IntArray {
        val out = IntArray(src.size)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                var sum = 0
                for (dy in -1..1) for (dx in -1..1) sum += src[(y + dy) * w + x + dx]
                out[y * w + x] = sum / 9
            }
        }
        return out
    }

    private fun flagsOf(frame: LumaImage, quad: Quad = page, found: Boolean = true) =
        PageQuality.assess(frame, quad, found)

    @Test
    fun a_sharp_printed_page_has_nothing_wrong() {
        assertThat(flagsOf(printedPage())).isEqualTo(0)
    }

    @Test
    fun a_smeared_page_is_blurry() {
        assertThat(flagsOf(printedPage(softness = 10)) and QualityFlag.BLURRY).isEqualTo(QualityFlag.BLURRY)
    }

    @Test
    fun a_blank_page_is_not_called_blurry() {
        val blank = LumaImage(w, h, ByteArray(w * h) { 200.toByte() })
        assertThat(flagsOf(blank) and QualityFlag.BLURRY).isEqualTo(0)
    }

    @Test
    fun a_reflection_over_part_of_the_text_is_glare() {
        assertThat(flagsOf(printedPage(glare = true)) and QualityFlag.GLARE).isEqualTo(QualityFlag.GLARE)
    }

    @Test
    fun white_paper_with_little_print_under_a_lamp_is_not_glare() {
        val mostlyWhite = LumaImage(w, h, ByteArray(w * h) { 254.toByte() })
        assertThat(flagsOf(mostlyWhite) and QualityFlag.GLARE).isEqualTo(0)
    }

    @Test
    fun a_page_that_reaches_the_border_is_cut_off() {
        val cut = Quad(Point(0f, 0.1f), Point(0.9f, 0.1f), Point(0.9f, 0.9f), Point(0f, 0.9f))
        assertThat(flagsOf(printedPage(), cut) and QualityFlag.CUT_OFF).isEqualTo(QualityFlag.CUT_OFF)
    }

    @Test
    fun the_viewfinder_crop_is_not_a_cut_off_page_when_no_page_was_found() {
        // With no detection the crop is the whole viewfinder, which touches the border by construction.
        assertThat(flagsOf(printedPage(), Quad.FULL, found = false) and QualityFlag.CUT_OFF).isEqualTo(0)
    }

    @Test
    fun several_problems_are_reported_together() {
        val both = flagsOf(printedPage(softness = 1, glare = true))
        // The reflection adds hard edges of its own, so the page is judged on glare and the flags still name it.
        assertThat(both and QualityFlag.GLARE).isEqualTo(QualityFlag.GLARE)
        assertThat(QualityFlag.names(both)).contains("glare")
    }
}
