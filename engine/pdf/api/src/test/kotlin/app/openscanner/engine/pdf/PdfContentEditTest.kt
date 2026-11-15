// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfContentEditTest {
    private fun replace(font: ByteArray, x: Float = 5f) = PdfContentEdit.ReplaceTextRun(
        pageIndex = 0,
        left = 10f,
        top = 10f,
        right = 100f,
        bottom = 20f,
        text = "new",
        fontBytes = font,
        sizePt = 12f,
        color = PdfRgb.BLACK,
        x = x,
        y = 18f,
    )

    @Test
    fun replace_text_runs_that_differ_in_font_are_not_equal() {
        val a = replace(byteArrayOf(1, 2, 3))
        val b = replace(byteArrayOf(9, 9, 9))
        assertThat(a).isNotEqualTo(b)
        assertThat(a).isEqualTo(replace(byteArrayOf(1, 2, 3)))
        assertThat(a.hashCode()).isEqualTo(replace(byteArrayOf(1, 2, 3)).hashCode())
    }

    @Test
    fun replace_text_runs_that_differ_in_position_are_not_equal() {
        assertThat(replace(byteArrayOf(1), x = 5f)).isNotEqualTo(replace(byteArrayOf(1), x = 50f))
    }
}
