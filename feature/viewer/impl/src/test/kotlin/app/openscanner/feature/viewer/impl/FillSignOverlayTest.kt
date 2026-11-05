// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.ui.geometry.Offset
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Where Fill & Sign draws a field's outline on the screen (FR-FRM-002): the same place a tap on that field is taken from. */
class FillSignOverlayTest {
    @Test
    fun `a field's outline sits where the field is on an untrimmed page`() {
        val at = fieldOutlineTopLeft(
            rect = PdfRect(100f, 40f, 300f, 56f),
            crop = null,
            scale = 2f,
            frameLeft = 10f,
            frameTop = 20f,
            scrollX = 0f,
            scrollY = 0f,
        )
        assertThat(at).isEqualTo(Offset(210f, 100f))
    }

    @Test
    fun `on a trimmed page the outline is taken from the crop's corner, as the search highlights are`() {
        val at = fieldOutlineTopLeft(
            rect = PdfRect(100f, 40f, 300f, 56f),
            crop = PdfRect(40f, 30f, 500f, 700f),
            scale = 2f,
            frameLeft = 10f,
            frameTop = 20f,
            scrollX = 0f,
            scrollY = 0f,
        )
        // The page is laid out from its content box: (100 - 40) * 2 and (40 - 30) * 2 from the frame's corner.
        assertThat(at).isEqualTo(Offset(130f, 40f))
    }

    @Test
    fun `the scroll moves the outline with the page`() {
        val at = fieldOutlineTopLeft(
            rect = PdfRect(100f, 40f, 300f, 56f),
            crop = null,
            scale = 1f,
            frameLeft = 10f,
            frameTop = 20f,
            scrollX = 5f,
            scrollY = 7f,
        )
        assertThat(at).isEqualTo(Offset(105f, 53f))
    }

    @Test
    fun `a picture waiting to be written is boxed around its centre, at its own size, on a page of any size`() {
        val picture = PendingPicture(page = 0, centreX = 0.5f, centreY = 0.25f, assetId = "a", widthPt = 100f, heightPt = 40f)
        val box = pendingPictureBox(picture, pageWidth = 400f, pageHeight = 800f)
        assertThat(box.left).isWithin(1e-4f).of(150f)
        assertThat(box.top).isWithin(1e-4f).of(180f)
        assertThat(box.right).isWithin(1e-4f).of(250f)
        assertThat(box.bottom).isWithin(1e-4f).of(220f)
    }
}
