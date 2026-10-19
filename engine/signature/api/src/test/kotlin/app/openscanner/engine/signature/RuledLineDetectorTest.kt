// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.signature

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RuledLineDetectorTest {
    private val white = SignatureBitmap.argb(255, 255, 255, 255)
    private val dark = SignatureBitmap.argb(255, 30, 30, 30)

    private fun page(width: Int = 300, height: Int = 200): IntArray = IntArray(width * height) { white }

    private fun fillRows(pixels: IntArray, width: Int, fromRow: Int, toRow: Int, fromCol: Int, toCol: Int, colour: Int) {
        for (y in fromRow..toRow) for (x in fromCol until toCol) pixels[y * width + x] = colour
    }

    @Test
    fun a_rule_is_found_with_its_extent_and_its_lowest_row() {
        val pixels = page()
        fillRows(pixels, 300, 149, 150, 40, 260, dark)
        val lines = RuledLineDetector.horizontalLines(SignatureBitmap(300, 200, pixels))
        assertThat(lines).hasSize(1)
        assertThat(lines[0].bottom).isEqualTo(150)
        assertThat(lines[0].left).isEqualTo(40)
        assertThat(lines[0].right).isEqualTo(260)
    }

    @Test
    fun several_rules_are_found_separately() {
        val pixels = page()
        fillRows(pixels, 300, 60, 61, 20, 280, dark)
        fillRows(pixels, 300, 120, 121, 20, 280, dark)
        fillRows(pixels, 300, 180, 180, 20, 280, dark)
        val lines = RuledLineDetector.horizontalLines(SignatureBitmap(300, 200, pixels))
        assertThat(lines.map { it.bottom }).containsExactly(61, 121, 180).inOrder()
    }

    @Test
    fun short_dark_marks_are_not_rules() {
        val pixels = page()
        // Letter-sized strokes: short runs in several rows.
        fillRows(pixels, 300, 50, 60, 40, 52, dark)
        fillRows(pixels, 300, 50, 60, 70, 82, dark)
        fillRows(pixels, 300, 50, 60, 100, 112, dark)
        assertThat(RuledLineDetector.horizontalLines(SignatureBitmap(300, 200, pixels))).isEmpty()
    }

    @Test
    fun a_thick_dark_band_is_a_bar_and_not_a_rule() {
        val pixels = page()
        fillRows(pixels, 300, 100, 120, 10, 290, dark)
        assertThat(RuledLineDetector.horizontalLines(SignatureBitmap(300, 200, pixels))).isEmpty()
    }

    @Test
    fun a_faint_line_below_the_dark_level_is_not_seen() {
        val pixels = page()
        val faint = SignatureBitmap.argb(255, 200, 200, 200)
        fillRows(pixels, 300, 90, 91, 20, 280, faint)
        assertThat(RuledLineDetector.horizontalLines(SignatureBitmap(300, 200, pixels), darkLevel = 150)).isEmpty()
        assertThat(RuledLineDetector.horizontalLines(SignatureBitmap(300, 200, pixels), darkLevel = 230)).hasSize(1)
    }

    @Test
    fun a_blank_page_has_no_rules() {
        assertThat(RuledLineDetector.horizontalLines(SignatureBitmap(300, 200, page()))).isEmpty()
    }

    @Test
    fun rasterline_must_have_width() {
        assertThat(runCatching { RasterLine(left = 5, right = 5, bottom = 1) }.isFailure).isTrue()
    }
}
