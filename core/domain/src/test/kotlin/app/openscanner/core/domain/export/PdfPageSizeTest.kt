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
    fun an_a4_shaped_scan_is_an_a4_page_whatever_its_pixel_count() {
        // A 2480 x 3508 render (300 dpi) and a 1240 x 1754 one (150 dpi) are the same sheet of paper (A4-D1).
        for ((width, height) in listOf(2480 to 3508, 1240 to 1754)) {
            val (w, h) = pageSizeInPoints(page(width, height), PaperPreset.AUTO, regionPaper = PaperPreset.LETTER)

            assertThat(millimetres(w)).isWithin(0.1f).of(210f)
            assertThat(millimetres(h)).isWithin(0.1f).of(297f)
        }
    }

    @Test
    fun a_letter_shaped_scan_is_a_letter_page_even_where_a4_is_the_paper() {
        val (w, h) = pageSizeInPoints(page(2550, 3300), PaperPreset.AUTO, regionPaper = PaperPreset.A4)

        assertThat(millimetres(w)).isWithin(0.1f).of(215.9f)
        assertThat(millimetres(h)).isWithin(0.1f).of(279.4f)
    }

    @Test
    fun a_legal_scan_held_sideways_is_a_landscape_legal_page() {
        val (w, h) = pageSizeInPoints(page(4200, 2550), PaperPreset.AUTO, regionPaper = PaperPreset.A4)

        assertThat(millimetres(w)).isWithin(0.1f).of(355.6f)
        assertThat(millimetres(h)).isWithin(0.1f).of(215.9f)
    }

    @Test
    fun a_shape_a_little_off_a4_still_snaps_and_one_well_off_does_not() {
        // 2 % longer than A4 is a straightening error; 6 % is another shape.
        val near = pageSizeInPoints(page(1000, 1443), PaperPreset.AUTO, regionPaper = PaperPreset.LETTER)
        val far = pageSizeInPoints(page(1000, 1500), PaperPreset.AUTO, regionPaper = PaperPreset.LETTER)

        assertThat(millimetres(near.first)).isWithin(0.1f).of(210f)
        assertThat(millimetres(far.first)).isNotWithin(1f).of(210f)
    }

    @Test
    fun a_receipt_keeps_its_shape_with_its_long_side_the_papers() {
        val (w, h) = pageSizeInPoints(page(600, 2400), PaperPreset.AUTO, regionPaper = PaperPreset.A4)

        assertThat(millimetres(h)).isWithin(0.1f).of(297f)
        assertThat(h / w).isWithin(0.001f).of(4f)
    }

    @Test
    fun a_card_keeps_its_shape_and_fits_on_the_regions_paper() {
        // An ID-1 card's shape (85.6 x 54) is no sheet's; on Letter it is as wide as Letter is long, and no larger.
        val (w, h) = pageSizeInPoints(page(1712, 1080), PaperPreset.AUTO, regionPaper = PaperPreset.LETTER)

        assertThat(millimetres(w)).isWithin(0.1f).of(279.4f)
        assertThat(w / h).isWithin(0.001f).of(1712f / 1080f)
        assertThat(millimetres(h)).isAtMost(215.9f)
    }

    @Test
    fun a_square_page_is_fitted_inside_the_paper_not_past_its_short_side() {
        val (w, h) = pageSizeInPoints(page(2000, 2000), PaperPreset.AUTO, regionPaper = PaperPreset.A4)

        assertThat(millimetres(w)).isWithin(0.1f).of(210f)
        assertThat(millimetres(h)).isWithin(0.1f).of(210f)
    }

    @Test
    fun the_regions_paper_is_letter_in_the_americas_that_use_it_and_a4_elsewhere() {
        assertThat(RegionPaper.forCountry("US")).isEqualTo(PaperPreset.LETTER)
        assertThat(RegionPaper.forCountry("ph")).isEqualTo(PaperPreset.LETTER)
        assertThat(RegionPaper.forCountry("IN")).isEqualTo(PaperPreset.A4)
        assertThat(RegionPaper.forCountry("")).isEqualTo(PaperPreset.A4)
    }
}
