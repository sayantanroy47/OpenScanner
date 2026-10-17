// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.model.PdfReadingTheme
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ReadingPixelsTest {
    private val page = 100f

    /** A tile of [width] by [height] pixels, every channel [value] and opaque. */
    private fun tile(width: Int, height: Int, value: Int = 255): RenderedTile {
        val bytes = ByteArray(width * height * 4)
        for (index in 0 until width * height) {
            bytes[index * 4] = value.toByte()
            bytes[index * 4 + 1] = value.toByte()
            bytes[index * 4 + 2] = value.toByte()
            bytes[index * 4 + 3] = 255.toByte()
        }
        return RenderedTile(width, height, bytes)
    }

    private fun request(width: Int, height: Int, scale: Float = 1f, left: Int = 0, top: Int = 0) =
        TileRequest(page = 0, scale = scale, left = left, top = top, width = width, height = height)

    /** The red, green, blue and alpha of the pixel at ([x], [y]), as unsigned values. */
    private fun RenderedTile.pixel(x: Int, y: Int): IntArray {
        val at = (y * width + x) * 4
        return IntArray(4) { rgba[at + it].toInt() and 0xFF }
    }

    private fun render(
        theme: PdfReadingTheme,
        source: RenderedTile,
        request: TileRequest = request(source.width, source.height),
        pictures: List<PdfRect> = emptyList(),
        pageWidth: Float = page,
        pageHeight: Float = page,
    ) = ReadingPixels.render(theme, source, request, pageWidth, pageHeight, pictures)

    @Test
    fun paper_is_the_tile_itself() {
        val source = tile(4, 4)
        assertThat(render(PdfReadingTheme.PAPER, source)).isSameInstanceAs(source)
    }

    @Test
    fun night_turns_white_paper_dark_and_black_text_light() {
        val paper = render(PdfReadingTheme.NIGHT, tile(4, 4, value = 255))
        assertThat(paper.pixel(0, 0).toList()).containsExactly(0, 0, 0, 255).inOrder()

        val text = render(PdfReadingTheme.NIGHT, tile(4, 4, value = 0))
        assertThat(text.pixel(3, 3).toList()).containsExactly(255, 255, 255, 255).inOrder()
    }

    @Test
    fun night_keeps_the_tile_the_same_size_and_opaque() {
        val inverted = render(PdfReadingTheme.NIGHT, tile(6, 3))
        assertThat(inverted.width).isEqualTo(6)
        assertThat(inverted.height).isEqualTo(3)
        assertThat(inverted.rgba.size).isEqualTo(6 * 3 * 4)
        assertThat(inverted.pixel(5, 2)[3]).isEqualTo(255)
    }

    @Test
    fun night_does_not_change_the_tile_it_was_given() {
        val source = tile(4, 4, value = 255)
        render(PdfReadingTheme.NIGHT, source)
        assertThat(source.pixel(0, 0)[0]).isEqualTo(255)
    }

    @Test
    fun night_keeps_a_picture_as_it_is_drawn() {
        val source = tile(8, 8, value = 255)
        val picture = PdfRect(2f, 2f, 6f, 6f)

        val out = render(PdfReadingTheme.NIGHT, source, pictures = listOf(picture))

        assertThat(out.pixel(3, 3)[0]).isEqualTo(255)
        assertThat(out.pixel(0, 0)[0]).isEqualTo(0)
    }

    @Test
    fun a_picture_that_covers_most_of_the_page_is_a_scan_and_is_inverted_like_text() {
        val source = tile(8, 8, value = 255)
        val scan = PdfRect(0f, 0f, 100f, 90f)

        val out = render(PdfReadingTheme.NIGHT, source, pictures = listOf(scan))

        assertThat(out.pixel(3, 3)[0]).isEqualTo(0)
    }

    @Test
    fun a_picture_just_under_the_scan_share_is_kept() {
        val source = tile(8, 8, value = 255)
        // 80 by 100 of a 100 by 100 page: 0.8 of the page, under the 0.85 that makes a scan.
        val picture = PdfRect(0f, 0f, 80f, 100f)

        val out = render(PdfReadingTheme.NIGHT, source, pictures = listOf(picture))

        assertThat(out.pixel(3, 3)[0]).isEqualTo(255)
    }

    @Test
    fun a_picture_is_clipped_to_the_page_before_it_is_kept() {
        val source = tile(16, 16, value = 255)
        val picture = PdfRect(-50f, -50f, 10f, 10f)

        val out = render(PdfReadingTheme.NIGHT, source, pictures = listOf(picture))

        assertThat(out.pixel(5, 5)[0]).isEqualTo(255)
        assertThat(out.pixel(12, 12)[0]).isEqualTo(0)
    }

    @Test
    fun the_picture_mask_follows_the_tile_offset_and_scale() {
        // The tile starts at pixel 4 of a page drawn at two pixels a point: a picture from 1 to 5 points is pixels 2 to 10 of the
        // page, which is pixels 0 to 5 of this tile.
        val source = tile(8, 1, value = 255)
        val request = request(width = 8, height = 1, scale = 2f, left = 4)

        val out = render(PdfReadingTheme.NIGHT, source, request = request, pictures = listOf(PdfRect(1f, 0f, 5f, 10f)))

        assertThat(out.pixel(5, 0)[0]).isEqualTo(255)
        assertThat(out.pixel(6, 0)[0]).isEqualTo(0)
    }

    @Test
    fun the_mask_marks_exactly_the_pixels_inside_a_picture() {
        val mask = ReadingPixels.pictureMask(
            width = 10,
            height = 10,
            request = request(10, 10),
            pictures = listOf(PdfRect(2f, 3f, 5f, 7f)),
        )
        assertThat(mask.count { it }).isEqualTo(3 * 4)
        assertThat(mask[3 * 10 + 2]).isTrue()
        assertThat(mask[6 * 10 + 4]).isTrue()
        assertThat(mask[7 * 10 + 4]).isFalse()
    }

    @Test
    fun a_picture_outside_the_tile_marks_nothing() {
        val mask = ReadingPixels.pictureMask(4, 4, request(4, 4), listOf(PdfRect(50f, 50f, 60f, 60f)))
        assertThat(mask.none { it }).isTrue()
    }

    @Test
    fun naturalPictures_drops_empty_boxes_and_refuses_a_page_with_no_area() {
        assertThat(ReadingPixels.naturalPictures(listOf(PdfRect(5f, 5f, 5f, 9f)), page, page)).isEmpty()
        assertThat(ReadingPixels.naturalPictures(listOf(PdfRect(0f, 0f, 10f, 10f)), 0f, page)).isEmpty()
    }

    @Test
    fun a_scan_is_recognised_by_its_share_of_the_page_not_by_its_count() {
        val small = PdfRect(0f, 0f, 10f, 10f)
        val scan = PdfRect(0f, 0f, 100f, 90f)
        assertThat(ReadingPixels.naturalPictures(listOf(small, small), page, page)).hasSize(2)
        assertThat(ReadingPixels.naturalPictures(listOf(small, scan), page, page)).isEmpty()
    }

    @Test
    fun sepia_warms_white_paper_so_blue_is_below_red() {
        val out = render(PdfReadingTheme.SEPIA, tile(4, 4, value = 255))
        val pixel = out.pixel(1, 1)
        assertThat(pixel[0]).isEqualTo(255)
        assertThat(pixel[2]).isLessThan(pixel[0])
        assertThat(pixel[2]).isAtLeast(200)
    }

    @Test
    fun sepia_keeps_black_black() {
        val out = render(PdfReadingTheme.SEPIA, tile(2, 2, value = 0))
        assertThat(out.pixel(0, 0).take(3)).containsExactly(0, 0, 0).inOrder()
    }

    @Test
    fun sepia_leaves_a_picture_as_it_is_drawn() {
        val source = tile(8, 8, value = 40)
        val out = render(PdfReadingTheme.SEPIA, source, pictures = listOf(PdfRect(2f, 2f, 6f, 6f)))
        assertThat(out.pixel(3, 3).take(3)).containsExactly(40, 40, 40).inOrder()
        assertThat(out.pixel(0, 0)[0]).isNotEqualTo(40)
    }

    @Test
    fun the_sepia_matrix_is_clamped_to_a_byte() {
        assertThat(ReadingPixels.sepiaRed(255, 255, 255)).isEqualTo(255)
        assertThat(ReadingPixels.sepiaBlue(255, 255, 255)).isEqualTo(238)
        assertThat(ReadingPixels.sepiaGreen(0, 0, 0)).isEqualTo(0)
    }
}
