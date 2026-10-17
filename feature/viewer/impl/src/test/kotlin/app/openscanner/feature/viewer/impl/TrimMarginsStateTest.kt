// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrimMarginsStateTest {
    private val letter = PdfSize(612f, 792f)
    private val box = PdfRect(left = 50f, top = 60f, right = 500f, bottom = 700f)

    private fun state(trim: Boolean, boxes: Map<Int, PdfRect> = mapOf(0 to box)) = PdfViewerState(
        loading = false,
        pageCount = 2,
        sizes = mapOf(0 to letter, 1 to letter),
        trimMargins = trim,
        trimBoxes = boxes,
    )

    @Test
    fun with_trim_margins_off_every_page_is_laid_out_whole() {
        val s = state(trim = false)

        assertThat(s.layoutSize(0)).isEqualTo(letter)
        assertThat(s.cropOf(0)).isNull()
    }

    @Test
    fun with_trim_margins_on_a_page_is_laid_out_at_its_content_box() {
        val s = state(trim = true)

        assertThat(s.layoutSize(0)).isEqualTo(PdfSize(width = 450f, height = 640f))
        assertThat(s.cropOf(0)).isEqualTo(box)
    }

    @Test
    fun a_page_with_no_box_is_laid_out_whole_even_when_trim_margins_are_on() {
        val s = state(trim = true)

        assertThat(s.layoutSize(1)).isEqualTo(letter)
        assertThat(s.cropOf(1)).isNull()
    }

    @Test
    fun a_page_that_is_not_read_yet_has_no_layout_size() {
        assertThat(state(trim = true).layoutSize(5)).isNull()
    }
}
