// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.PageSize
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.Recipe
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A PDF page is the size of the paper the page was made for, so it prints at the size it was composed at (M1 1.7-03). */
class PdfPageSizeTest {
    private fun page(widthPx: Int, heightPx: Int, recipe: Recipe = Recipe()) =
        ExportPage(index = 0, jpeg = ByteArray(1), widthPx = widthPx, heightPx = heightPx, recipe = recipe)

    private fun millimetres(points: Float) = points / 72f * 25.4f

    @Test
    fun a_page_composed_onto_a4_is_an_a4_page_whatever_its_pixels() {
        val sheet = page(1654, 2339, Recipe(pageSize = PageSize(preset = PaperPreset.A4)))

        val (w, h) = pageSizeInPoints(sheet, PaperPreset.AUTO)

        assertThat(millimetres(w)).isWithin(0.1f).of(210f)
        assertThat(millimetres(h)).isWithin(0.1f).of(297f)
    }

    @Test
    fun a_card_on_that_a4_sheet_measures_85_6_millimetres_at_100_percent() {
        val sheetWidthPx = 1654
        val cardWidthPx = 675
        val a4 = page(sheetWidthPx, 2339, Recipe(pageSize = PageSize(preset = PaperPreset.A4)))
        val (w, _) = pageSizeInPoints(a4, PaperPreset.AUTO)

        val cardMm = millimetres(w) * cardWidthPx / sheetWidthPx

        assertThat(cardMm).isWithin(0.3f).of(85.6f)
    }

    @Test
    fun the_exports_own_paper_wins_over_the_pages() {
        val sheet = page(1654, 2339, Recipe(pageSize = PageSize(preset = PaperPreset.A4)))

        val (w, _) = pageSizeInPoints(sheet, PaperPreset.LETTER)

        assertThat(millimetres(w)).isWithin(0.1f).of(215.9f)
    }

    @Test
    fun a_landscape_picture_gets_a_landscape_sheet() {
        val wide = page(2339, 1654, Recipe(pageSize = PageSize(preset = PaperPreset.A4)))

        val (w, h) = pageSizeInPoints(wide, PaperPreset.AUTO)

        assertThat(w).isGreaterThan(h)
    }

    @Test
    fun a_page_with_no_paper_keeps_its_shape_at_150_dpi() {
        val (w, h) = pageSizeInPoints(page(1500, 750), PaperPreset.AUTO)

        assertThat(w).isWithin(0.01f).of(720f)
        assertThat(h).isWithin(0.01f).of(360f)
    }
}
