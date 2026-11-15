// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * S10: a picture that is the page (a scan, a page photographed close) is kept whole when the outline found in it lies on print;
 * a page on a table or a wall keeps its outline.
 */
class PageBorderTest {
    private val w = 800
    private val h = 1000

    private fun quad(l: Float, t: Float, r: Float, b: Float) = Quad(Point(l, t), Point(r, t), Point(r, b), Point(l, b))

    /** A [w] x [h] picture of [background] with a [paper] page from (x0, y0) to (x1, y1) printed with rows of words. */
    private fun picture(background: Int, paper: Int, x0: Int, y0: Int, x1: Int, y1: Int, margin: Int = 20): ByteArray {
        val px = ByteArray(w * h) { background.toByte() }
        for (y in y0 until y1) for (x in x0 until x1) px[y * w + x] = paper.toByte()
        // Rows of words 8 px high every 24 px, words 30 px wide with 10 px between them, up to [margin] from the page's edges.
        var y = y0 + margin
        while (y + 8 <= y1 - margin) {
            var x = x0 + margin + (y / 24 % 3) * 7
            while (x + 30 <= x1 - margin) {
                // Letters 3 px wide with 2 px between them, as print has.
                for (yy in y until y + 8) for (xx in x until x + 30) if ((xx - x) % 5 < 3) px[yy * w + xx] = INK.toByte()
                x += 40
            }
            y += 24
        }
        return px
    }

    @Test
    fun a_scan_whose_outline_cuts_its_text_column_is_kept_whole() {
        // text_01's case: the left side 12 % inside the picture, through the first letters of every line; the rest a few per cent in.
        val scan = LumaImage(w, h, picture(PAPER, PAPER, 0, 0, w, h))
        assertThat(PageBorder.runsToBorder(scan, quad(0.12f, 0.05f, 0.95f, 0.96f))).isTrue()
    }

    @Test
    fun a_scan_with_a_dark_scanner_band_along_one_side_is_kept_whole() {
        val px = picture(PAPER, PAPER, 0, 0, w, h)
        for (y in 0 until h) for (x in w - 24 until w) px[y * w + x] = 20
        val scan = LumaImage(w, h, px)
        // The right side on the band's inner edge (3 % in), the others on the print.
        assertThat(PageBorder.runsToBorder(scan, quad(0.06f, 0.04f, 0.97f, 0.95f))).isTrue()
    }

    @Test
    fun a_scan_on_grey_paper_is_kept_whole() {
        val scan = LumaImage(w, h, picture(170, 170, 0, 0, w, h))
        assertThat(PageBorder.runsToBorder(scan, quad(0.08f, 0.07f, 0.9f, 0.93f))).isTrue()
    }

    @Test
    fun a_page_on_a_dark_table_keeps_its_outline() {
        val photo = LumaImage(w, h, picture(60, PAPER, 200, 200, 600, 800))
        assertThat(PageBorder.runsToBorder(photo, quad(0.25f, 0.2f, 0.75f, 0.8f))).isFalse()
    }

    @Test
    fun a_page_on_a_light_wall_keeps_its_outline() {
        // The wall is 30 grey levels darker than the paper: light, but not the same paper.
        val photo = LumaImage(w, h, picture(PAPER - 30, PAPER, 120, 150, 680, 850))
        assertThat(PageBorder.runsToBorder(photo, quad(0.15f, 0.15f, 0.85f, 0.85f))).isFalse()
    }

    @Test
    fun a_page_filling_most_of_the_frame_with_table_beyond_one_side_keeps_its_outline() {
        // Paper runs off three sides; beyond the left side, 15 % of the picture, is a dark table: that side is a real edge.
        val photo = LumaImage(w, h, picture(50, PAPER, 120, 0, w, h))
        assertThat(PageBorder.runsToBorder(photo, quad(0.15f, 0.03f, 0.96f, 0.97f))).isFalse()
    }

    /** [picture]'s scan with printed pictures (dark blocks) just inside x = [line], over [share] of the height in three blocks. */
    private fun scanWithPicturesInside(line: Int, share: Float): ByteArray {
        val px = picture(PAPER, PAPER, 0, 0, w, h)
        val block = (h * share / 3).toInt()
        for (i in 0 until 3) {
            val top = 60 + i * (h - 120) / 3
            for (y in top until top + block) for (x in line until line + 120) px[y * w + x] = PRINTED_PICTURE.toByte()
        }
        return px
    }

    @Test
    fun a_scan_whose_outline_runs_along_printed_pictures_is_kept_whole() {
        // text_01 as the phone decodes it (DT5): a third of the left side has a printed picture just inside it, so the level read
        // there is the picture's and the paper beyond is far brighter. The side's own paper level says it is the same paper.
        val scan = LumaImage(w, h, scanWithPicturesInside(line = 96, share = 0.33f))
        val outline = quad(0.12f, 0.05f, 0.95f, 0.96f)
        assertThat(PageBorder.classify(scan, outline, side = 3)).isEqualTo(PageBorder.Side.FAR)
        assertThat(PageBorder.classify(scan, outline, side = 3, wide = true)).isEqualTo(PageBorder.Side.PAPER)
        assertThat(PageBorder.runsToBorder(scan, outline)).isTrue()
    }

    @Test
    fun a_smaller_outline_along_printed_pictures_keeps_its_outline() {
        // The same pictures inside the left side of an outline under half the picture: a card or a sheet on pale paper looks like this.
        val scan = LumaImage(w, h, scanWithPicturesInside(line = 96, share = 0.33f))
        assertThat(PageBorder.runsToBorder(scan, quad(0.12f, 0.05f, 0.62f, 0.6f))).isFalse()
    }

    @Test
    fun a_large_shaded_page_on_a_white_table_keeps_its_outline() {
        // The page covers most of the picture and is 60 grey levels darker than the white table beyond its left side, all along it:
        // the side's own level is the page's, so the table is not read as paper.
        val photo = LumaImage(w, h, picture(PAPER, PAPER - 60, 120, 0, w, h))
        assertThat(PageBorder.runsToBorder(photo, quad(0.15f, 0.03f, 0.96f, 0.97f))).isFalse()
    }

    @Test
    fun a_small_outline_on_plain_paper_is_never_the_whole_picture() {
        // A label 20 % x 30 % of the picture on a sheet of the same paper: the outline is the label, not print.
        val sheet = LumaImage(w, h, ByteArray(w * h) { PAPER.toByte() })
        assertThat(PageBorder.runsToBorder(sheet, quad(0.4f, 0.35f, 0.6f, 0.65f))).isFalse()
    }

    private companion object {
        const val PAPER = 235
        const val INK = 40
        const val PRINTED_PICTURE = 150
    }
}
