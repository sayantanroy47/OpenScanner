// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.graphics.Bitmap
import app.openscanner.engine.pdf.RgbPage
import java.io.ByteArrayOutputStream

/**
 * The page's pixels as a PNG (FR-CNV-013). PNG is lossless, so the bytes decode to exactly the colours the renderer drew.
 * Shared by the archival export and the PDF-to-pictures PNG output, which both must keep the page as it was drawn.
 */
internal fun RgbPage.pngBytes(): ByteArray {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        // A row at a time: each row is converted into one reusable buffer and written into the bitmap, so no second full-size
        // array of colours is held beside the bitmap, which is what a page of 6000 pixels a side would otherwise double.
        val row = IntArray(width)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val at = (y * width + x) * RgbPage.CHANNELS
                val red = rgb[at].toInt() and BYTE
                val green = rgb[at + 1].toInt() and BYTE
                val blue = rgb[at + 2].toInt() and BYTE
                row[x] = (OPAQUE shl SHIFT_ALPHA) or (red shl SHIFT_RED) or (green shl SHIFT_GREEN) or blue
            }
            bitmap.setPixels(row, 0, width, 0, y, width, 1)
        }
        return ByteArrayOutputStream().use { out ->
            // PNG is lossless, so the quality argument is ignored by the format.
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)) {
                throw ConversionException(ConversionFailure.RENDER_FAILED)
            }
            out.toByteArray()
        }
    } finally {
        bitmap.recycle()
    }
}

private const val BYTE = 0xFF
private const val OPAQUE = 0xFF
private const val SHIFT_ALPHA = 24
private const val SHIFT_RED = 16
private const val SHIFT_GREEN = 8
private const val PNG_QUALITY = 100
