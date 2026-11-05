// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.idphoto.impl

import app.openscanner.core.domain.idphoto.PrintSheet
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** M1 1.20-02: the print sheet's PDF page is the paper's own size in points, so nothing is scaled on the way to the printer. */
class SheetPrintTest {
    @Test
    fun each_sheet_is_the_standard_page_size_in_points() {
        assertThat(SheetPrint.pagePoints(PrintSheet.Sheet.A4)).isEqualTo(595 to 842)
        assertThat(SheetPrint.pagePoints(PrintSheet.Sheet.LETTER)).isEqualTo(612 to 792)
        assertThat(SheetPrint.pagePoints(PrintSheet.Sheet.FOUR_BY_SIX)).isEqualTo(288 to 432)
        assertThat(SheetPrint.pagePoints(PrintSheet.Sheet.FIVE_BY_SEVEN)).isEqualTo(360 to 504)
    }
}
