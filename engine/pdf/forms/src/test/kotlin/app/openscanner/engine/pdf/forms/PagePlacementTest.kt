// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.PdfImageOverlay
import app.openscanner.engine.pdf.PdfTextOverlay
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PagePlacementTest {
    @Test
    fun `the rectangle is centred on the fraction of the page with the given size`() {
        val placement = PagePlacement(centreX = 0.5f, centreY = 0.5f, widthPt = 40f, heightPt = 20f)
        assertThat(placement.rectOn(pageWidth = 600f, pageHeight = 800f)).isEqualTo(PdfRect(280f, 390f, 320f, 410f))
    }

    @Test
    fun `the same fraction on pages of different sizes is the same place on each`() {
        val placement = PagePlacement(centreX = 0.9f, centreY = 0.9f, widthPt = 10f, heightPt = 10f)
        val a4 = placement.rectOn(595f, 842f)
        val letter = placement.rectOn(612f, 792f)
        assertThat((a4.left + a4.right) / 2f / 595f).isWithin(0.001f).of(0.9f)
        assertThat((letter.left + letter.right) / 2f / 612f).isWithin(0.001f).of(0.9f)
        assertThat((a4.top + a4.bottom) / 2f / 842f).isWithin(0.001f).of(0.9f)
        assertThat(a4.width).isEqualTo(10f)
        assertThat(letter.width).isEqualTo(10f)
    }

    @Test
    fun `a centre off the page or a size without area is refused`() {
        val refused = listOf(
            { PagePlacement(centreX = 1.5f, centreY = 0.5f, widthPt = 1f, heightPt = 1f) },
            { PagePlacement(centreX = 0.5f, centreY = -0.1f, widthPt = 1f, heightPt = 1f) },
            { PagePlacement(centreX = 0.5f, centreY = 0.5f, widthPt = 0f, heightPt = 1f) },
            { PagePlacement(centreX = 0.5f, centreY = 0.5f, widthPt = 1f, heightPt = -2f) },
        )
        refused.forEach { build ->
            val failure = runCatching { build() }.exceptionOrNull()
            assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun `a picture goes on each selected page that has a known size, and no other`() {
        val png = byteArrayOf(1, 2, 3)
        val placement = PagePlacement(0.8f, 0.9f, 60f, 30f)
        val sizes = mapOf(0 to (600f to 800f), 2 to (500f to 700f))
        val overlays = pictureOverlays(listOf(0, 1, 2), png, placement, sizes)
        assertThat(overlays).hasSize(2)
        val first = overlays[0] as PdfImageOverlay
        assertThat(first.pageIndex).isEqualTo(0)
        assertThat(first.png).isEqualTo(png)
        assertThat(first.rect).isEqualTo(placement.rectOn(600f, 800f))
        assertThat((overlays[1] as PdfImageOverlay).pageIndex).isEqualTo(2)
    }

    @Test
    fun `a stamp line is drawn on each selected page in the same box`() {
        val placement = PagePlacement(0.2f, 0.95f, 120f, 14f)
        val sizes = mapOf(0 to (300f to 400f), 1 to (300f to 400f))
        val overlays = textOverlays(listOf(0, 1), "True copy", placement, sizes)
        assertThat(overlays).hasSize(2)
        overlays.forEach { overlay ->
            val text = overlay as PdfTextOverlay
            assertThat(text.text).isEqualTo("True copy")
            assertThat(text.rect).isEqualTo(placement.rectOn(300f, 400f))
        }
    }

    @Test
    fun `a page with no known size is skipped rather than guessed`() {
        val placement = PagePlacement(0.5f, 0.5f, 10f, 10f)
        assertThat(textOverlays(listOf(0, 3), "Ok", placement, mapOf(0 to (100f to 100f)))).hasSize(1)
        assertThat(pictureOverlays(listOf(3), byteArrayOf(9), placement, emptyMap())).isEmpty()
    }

    @Test
    fun `a signature is fitted inside its box, keeping its proportions and centred`() {
        // A wide signature in a tall-ish box: it fills the width and sits centred across the height.
        val placement = PagePlacement.fittingIn(PdfRect(100f, 200f, 300f, 300f), aspect = 4f, pageWidth = 600f, pageHeight = 800f)
        assertThat(placement).isNotNull()
        assertThat(placement!!.widthPt).isWithin(0.001f).of(200f)
        assertThat(placement.heightPt).isWithin(0.001f).of(50f)
        assertThat(placement.centreX).isWithin(0.001f).of(200f / 600f)
        assertThat(placement.centreY).isWithin(0.001f).of(250f / 800f)
    }

    @Test
    fun `a tall picture is limited by the height of the box`() {
        val placement = PagePlacement.fittingIn(PdfRect(0f, 0f, 200f, 50f), aspect = 0.5f, pageWidth = 400f, pageHeight = 400f)!!
        assertThat(placement.heightPt).isWithin(0.001f).of(50f)
        assertThat(placement.widthPt).isWithin(0.001f).of(25f)
    }

    @Test
    fun `a box with no area or a page with no size has nowhere to place a picture`() {
        assertThat(PagePlacement.fittingIn(PdfRect(10f, 10f, 10f, 40f), 1f, 600f, 800f)).isNull()
        assertThat(PagePlacement.fittingIn(PdfRect(10f, 10f, 40f, 40f), 1f, 0f, 800f)).isNull()
    }
}
