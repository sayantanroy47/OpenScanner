// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** R11a-002: copies laid touching (no gap) still carry a cut line round each, on their own outer pixels. */
class PrintSheetTest {
    @Test
    fun a_borderless_sheet_still_has_a_cut_line_round_each_copy() {
        // Two 4 x 4 copies side by side with no gap on an 8 x 4 sheet. The line is light grey (170) and sits on each copy's outer pixels.
        val layout = PrintSheet.Layout(
            sheetWidth = 8,
            sheetHeight = 4,
            turned = false,
            columns = 2,
            rows = 1,
            copyWidth = 4,
            copyHeight = 4,
            left = 0,
            top = 0,
            gap = 0,
        )
        val photo = PixelImage.filled(4, 4, 0, 0, 0)

        val sheet = PrintSheet.render(photo, layout)

        assertThat(sheet.red(0, 0)).isEqualTo(170)
        assertThat(sheet.red(3, 2)).isEqualTo(170)
        assertThat(sheet.red(4, 2)).isEqualTo(170)
        assertThat(sheet.red(1, 1)).isEqualTo(0)
    }
}
