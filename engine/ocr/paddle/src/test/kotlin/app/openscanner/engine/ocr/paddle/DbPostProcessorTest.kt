// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The DB post-process's box geometry against PaddleOCR's own (round 4, O1). Pure geometry: no model is run. */
class DbPostProcessorTest {
    private fun map(width: Int, height: Int, x0: Int, y0: Int, w: Int, h: Int): FloatArray {
        val map = FloatArray(width * height)
        for (y in y0 until y0 + h) for (x in x0 until x0 + w) map[y * width + x] = 0.9f
        return map
    }

    @Test
    fun a_blob_is_boxed_and_grown_as_paddleocr_boxes_it() {
        // A text blob 100 x 10 pixels. PaddleOCR's box is the min-area rectangle of the contour's pixel positions, 99 x 9, grown by
        // area * 1.5 / perimeter = 99 * 9 * 1.5 / 216 = 6.1875 a side: 111.375 x 21.375. The old half-pixel padding made it 113.6 x 23.6.
        val box = DbPostProcessor().boxes(map(200, 40, 50, 15, 100, 10), 200, 40).single()
        assertThat(box.length).isWithin(0.01f).of(111.375f)
        assertThat(box.height).isWithin(0.01f).of(21.375f)
        assertThat(box.center.x).isWithin(0.01f).of(100f)
        assertThat(box.center.y).isWithin(0.01f).of(20f)
    }

    @Test
    fun a_blob_too_thin_to_be_text_is_dropped() {
        // Two pixels tall: the rectangle through the pixel centres is 1 tall, under the minimum of 3.
        assertThat(DbPostProcessor().boxes(map(200, 40, 50, 15, 100, 2), 200, 40)).isEmpty()
    }
}
