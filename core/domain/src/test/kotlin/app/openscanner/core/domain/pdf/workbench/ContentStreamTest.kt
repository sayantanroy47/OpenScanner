// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ContentStreamTest {
    @Test
    fun `a placed page is drawn between q and Q with its matrix and resource name`() {
        val stream = ContentStream().place(ContentStream.xobject(3), Affine.translate(5f, 6f)).toString()

        assertThat(stream).isEqualTo("q 1 0 0 1 5 6 cm /OsX3 Do Q\n")
    }

    @Test
    fun `an image is placed with its unit square mapped onto its box`() {
        val stream = ContentStream().image(ContentStream.xobject(1), Box(10f, 20f, 110f, 70f)).toString()

        assertThat(stream).isEqualTo("q 100 0 0 50 10 20 cm /OsX1 Do Q\n")
    }

    @Test
    fun `text is drawn in the stamp font, at the origin of its transform`() {
        val stream = ContentStream().text("Page 1", 9f, Affine.translate(36f, 40f)).toString()

        assertThat(stream).isEqualTo("q 1 0 0 1 36 40 cm\nBT /OsF1 9 Tf 0 0 Td (Page 1) Tj ET Q\n")
    }

    @Test
    fun `text with an opacity sets the named graphics state first`() {
        val stream = ContentStream().text("DRAFT", 48f, Affine.IDENTITY, alpha = 2).toString()

        assertThat(stream).contains("/OsGS2 gs\n")
        assertThat(stream).contains("BT /OsF1 48 Tf 0 0 Td (DRAFT) Tj ET Q")
    }

    @Test
    fun `parentheses and backslashes in text are escaped`() {
        assertThat(ContentStream.escape("a(b)c\\d")).isEqualTo("a\\(b\\)c\\\\d")
    }

    @Test
    fun `bytes outside printable ascii are written as three digit octal escapes`() {
        // 0xE9 is e-acute in Windows-1252: octal 351.
        assertThat(ContentStream.escape("é")).isEqualTo("\\351")
    }

    @Test
    fun `the euro sign and curly quotes have their Windows-1252 codes`() {
        assertThat(ContentStream.escape("€")).isEqualTo("\\200")
        assertThat(ContentStream.escape("“")).isEqualTo("\\223")
    }

    @Test
    fun `a stream is plain ascii, so no raw byte can confuse the content parser`() {
        val bytes = ContentStream().text("Résumé (draft)", 10f, Affine.IDENTITY).toBytes()

        assertThat(bytes.all { it >= 0 }).isTrue()
    }

    @Test
    fun `characters with no Windows-1252 code are refused before any is written`() {
        assertThat(ContentStream.isEncodable("Café €")).isTrue()
        assertThat(ContentStream.isEncodable("中文")).isFalse()
        assertThat(runCatching { ContentStream().text("中", 10f, Affine.IDENTITY) }.isFailure).isTrue()
    }

    @Test
    fun `the resource names are fixed by their index`() {
        assertThat(ContentStream.graphicsState(0)).isEqualTo("OsGS0")
        assertThat(ContentStream.xobject(12)).isEqualTo("OsX12")
        assertThat(ContentStream.FONT_NAME).isEqualTo("OsF1")
    }

    @Test
    fun `a centred watermark has its centre at the middle of the page`() {
        assertThat(WatermarkLayout.centre(612f, 792f)).isEqualTo(Pair(306f, 396f))
    }

    @Test
    fun `a rotated mark is centred on its point`() {
        val transform = WatermarkLayout.about(cx = 100f, cy = 200f, degrees = 0f, markWidth = 40f, markHeight = 20f)

        val (x, y) = transform.apply(20f, 10f) // the mark's own centre
        assertThat(x).isWithin(1e-3f).of(100f)
        assertThat(y).isWithin(1e-3f).of(200f)
    }

    @Test
    fun `tiles cover the page and are centred on it`() {
        val tiles = WatermarkLayout.tiles(pageWidth = 300f, pageHeight = 300f, markWidth = 100f, markHeight = 50f, gap = 0f)

        // Three columns of 100 fill the width exactly; six rows of 50 fill the height: the centres are at 50, 150, 250 and so on.
        assertThat(tiles.map { it.first }.distinct()).containsExactly(50f, 150f, 250f).inOrder()
        assertThat(tiles.map { it.second }.distinct()).hasSize(6)
        assertThat(tiles).hasSize(18)
    }

    @Test
    fun `tiles with a gap are spaced by the mark plus the gap and stay centred`() {
        val tiles = WatermarkLayout.tiles(pageWidth = 200f, pageHeight = 100f, markWidth = 50f, markHeight = 20f, gap = 10f)

        val xs = tiles.map { it.first }.distinct().sorted()
        assertThat(xs.zipWithNext { a, b -> b - a }.distinct()).containsExactly(60f)
        // Four columns of 50 with 10 between them are 230 wide, centred on a 200 point page, so the grid overhangs by 15 at each side.
        // The first mark's centre is therefore (200 - 230) / 2 + 25 = 10.
        assertThat(xs).hasSize(4)
        assertThat(xs.first()).isWithin(1e-3f).of(10f)
    }

    @Test
    fun `a mark larger than the page still gets one tile at the centre`() {
        val tiles = WatermarkLayout.tiles(pageWidth = 100f, pageHeight = 100f, markWidth = 400f, markHeight = 400f, gap = 0f)

        assertThat(tiles).hasSize(1)
        assertThat(tiles[0].first).isWithin(1e-3f).of(50f)
    }

    @Test
    fun `a mark with no area is refused`() {
        assertThat(runCatching { WatermarkLayout.tiles(100f, 100f, 0f, 10f, 0f) }.isFailure).isTrue()
    }
}
