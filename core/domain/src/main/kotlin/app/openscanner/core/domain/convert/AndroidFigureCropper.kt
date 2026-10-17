// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.openscanner.engine.office.OfficePicture
import app.openscanner.engine.ocr.layout.LayoutBox
import java.io.ByteArrayOutputStream

/**
 * Cuts a figure out of a page picture with the platform's bitmap codec (M5 5.3): the page is decoded, the figure's box is cut from it,
 * and the cut is written as a PNG that the office writers embed. A page that will not decode gives no picture, and the figure's place
 * is kept without one.
 */
class AndroidFigureCropper : FigureCropper {
    override fun crop(jpeg: ByteArray, box: LayoutBox): OfficePicture? {
        val page = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        try {
            val left = (box.left * page.width).toInt().coerceIn(0, page.width - 1)
            val top = (box.top * page.height).toInt().coerceIn(0, page.height - 1)
            val right = (box.right * page.width).toInt().coerceIn(left + 1, page.width)
            val bottom = (box.bottom * page.height).toInt().coerceIn(top + 1, page.height)
            val cut = Bitmap.createBitmap(page, left, top, right - left, bottom - top)
            try {
                val out = ByteArrayOutputStream()
                if (!cut.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)) return null
                return OfficePicture(out.toByteArray(), cut.width, cut.height)
            } finally {
                if (cut !== page) cut.recycle()
            }
        } finally {
            page.recycle()
        }
    }

    private companion object {
        /** PNG is lossless, so the quality is not used; the platform asks for a value anyway. */
        const val PNG_QUALITY = 100
    }
}
