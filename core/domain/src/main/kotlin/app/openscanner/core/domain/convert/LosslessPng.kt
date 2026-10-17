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
    val colours = IntArray(width * height)
    for (index in colours.indices) {
        val at = index * RgbPage.CHANNELS
        val red = rgb[at].toInt() and BYTE
        val green = rgb[at + 1].toInt() and BYTE
        val blue = rgb[at + 2].toInt() and BYTE
        colours[index] = (OPAQUE shl SHIFT_ALPHA) or (red shl SHIFT_RED) or (green shl SHIFT_GREEN) or blue
    }
    val bitmap = Bitmap.createBitmap(colours, width, height, Bitmap.Config.ARGB_8888)
    try {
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
