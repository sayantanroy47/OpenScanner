// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test

class PdfTrimTest {
    private val letter = PdfSize(width = 100f, height = 200f)

    /** A white render of [width] by [height] pixels, with a black block drawn over [left]..[right] by [top]..[bottom] (exclusive). */
    private fun render(width: Int, height: Int, left: Int, top: Int, right: Int, bottom: Int, shade: Int = 0): ByteArray {
        val rgba = ByteArray(width * height * 4) { 0xff.toByte() }
        for (y in top until bottom) {
            for (x in left until right) {
                val at = (y * width + x) * 4
                rgba[at] = shade.toByte()
                rgba[at + 1] = shade.toByte()
                rgba[at + 2] = shade.toByte()
            }
        }
        return rgba
    }

    @Test
    fun the_box_is_the_content_in_points_with_a_margin_of_padding() {
        // 50 px a point at scale 0.5: a 100x200 page is 50x100 px; content at px 10..30 by 20..40.
        val rgba = render(width = 50, height = 100, left = 10, top = 20, right = 30, bottom = 40)

        val box = PdfTrim.contentBox(letter, rgba, 50, 100, scale = 0.5f)!!

        assertThat(box.left).isWithin(0.01f).of(10f / 0.5f - PdfTrim.PADDING_POINTS)
        assertThat(box.top).isWithin(0.01f).of(20f / 0.5f - PdfTrim.PADDING_POINTS)
        assertThat(box.right).isWithin(0.01f).of(30f / 0.5f + PdfTrim.PADDING_POINTS)
        assertThat(box.bottom).isWithin(0.01f).of(40f / 0.5f + PdfTrim.PADDING_POINTS)
    }

    @Test
    fun a_blank_page_has_no_content_box() {
        val rgba = render(width = 50, height = 100, left = 0, top = 0, right = 0, bottom = 0)

        assertThat(PdfTrim.contentBox(letter, rgba, 50, 100, scale = 0.5f)).isNull()
    }

    @Test
    fun the_box_is_clamped_to_the_page() {
        val rgba = render(width = 50, height = 100, left = 0, top = 0, right = 50, bottom = 100)

        val box = PdfTrim.contentBox(letter, rgba, 50, 100, scale = 0.5f)!!

        assertThat(box.left).isEqualTo(0f)
        assertThat(box.top).isEqualTo(0f)
        assertThat(box.right).isEqualTo(letter.width)
        assertThat(box.bottom).isEqualTo(letter.height)
    }

    @Test
    fun a_faint_grey_scan_background_counts_as_paper_within_the_threshold() {
        // 240 is 15 below white: within the default threshold of 24, so it is margin.
        val faint = render(width = 50, height = 100, left = 0, top = 0, right = 50, bottom = 100, shade = 240)

        assertThat(PdfTrim.contentBox(letter, faint, 50, 100, scale = 0.5f)).isNull()
    }

    @Test
    fun a_dark_mark_counts_as_content() {
        val dark = render(width = 50, height = 100, left = 25, top = 50, right = 26, bottom = 51, shade = 100)

        assertThat(PdfTrim.contentBox(letter, dark, 50, 100, scale = 0.5f)).isNotNull()
    }

    @Test
    fun a_render_that_does_not_match_its_size_gives_no_box() {
        assertThat(PdfTrim.contentBox(letter, ByteArray(8), 50, 100, scale = 0.5f)).isNull()
    }

    @Test
    fun a_zero_scale_or_size_gives_no_box() {
        val rgba = render(width = 50, height = 100, left = 0, top = 0, right = 50, bottom = 100)

        assertThat(PdfTrim.contentBox(letter, rgba, 50, 100, scale = 0f)).isNull()
        assertThat(PdfTrim.contentBox(letter, rgba, 0, 100, scale = 0.5f)).isNull()
    }

    @Test
    fun a_pixel_is_paper_when_every_channel_is_near_white() {
        val near = byteArrayOf(0xf0.toByte(), 0xf0.toByte(), 0xf0.toByte(), 0)
        val dark = byteArrayOf(0xf0.toByte(), 0x10.toByte(), 0xf0.toByte(), 0)

        assertThat(PdfTrim.isPaper(near, 0, PdfTrim.DEFAULT_THRESHOLD)).isTrue()
        assertThat(PdfTrim.isPaper(dark, 0, PdfTrim.DEFAULT_THRESHOLD)).isFalse()
    }

    /** A document whose render fails with [failure]; every other member is unused by the trim box. */
    private class RenderFailingDocument(private val failure: Throwable) : PdfDocument {
        override val pageCount: Int get() = 1

        override suspend fun pageSize(index: Int): PdfSize = PdfSize(width = 100f, height = 200f)

        override suspend fun pageLabel(index: Int): String = unused()

        override suspend fun outline(): List<PdfOutlineItem> = unused()

        override suspend fun links(index: Int): List<PdfLink> = unused()

        override suspend fun renderTile(request: TileRequest): RenderedTile? = throw failure

        override suspend fun pageText(index: Int): PdfPageText = unused()

        override suspend fun close() = Unit

        private fun unused(): Nothing = throw UnsupportedOperationException("not used by the trim box")
    }

    @Test
    fun a_cancelled_render_is_rethrown_rather_than_shown_as_no_box() {
        val document = RenderFailingDocument(CancellationException("stop"))

        val thrown = runCatching { runBlocking { document.trimBoxOf(0) } }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(CancellationException::class.java)
    }

    @Test
    fun a_failed_render_falls_back_to_no_box_so_the_page_is_shown_whole() = runBlocking<Unit> {
        val document = RenderFailingDocument(IllegalStateException("renderer broke"))

        assertThat(document.trimBoxOf(0)).isNull()
    }
}
