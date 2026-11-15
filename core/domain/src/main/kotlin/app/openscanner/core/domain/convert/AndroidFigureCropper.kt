// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.openscanner.engine.office.OfficePicture
import app.openscanner.engine.ocr.layout.LayoutBox
import java.io.ByteArrayOutputStream

/**
 * Cuts a figure out of a page picture with the platform's bitmap codec (M5 5.3): the page is decoded, the figure's box is cut from it,
 * and the cut is written as a PNG (a JPEG when it is a photograph) that the office writers embed. A page that will not decode gives no picture, and the figure's place
 * is kept without one.
 */
class AndroidFigureCropper : FigureCropper {
    override fun crop(jpeg: ByteArray, box: LayoutBox): OfficePicture? = cropAll(jpeg, listOf(box)).first()

    /** The page is decoded once for all its boxes, and released once they are all cut. */
    override fun cropAll(jpeg: ByteArray, boxes: List<LayoutBox>): List<OfficePicture?> {
        val page = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return List(boxes.size) { null }
        try {
            return boxes.map { box -> cut(page, box) }
        } finally {
            page.recycle()
        }
    }

    /** The part of [page] inside [box], as a PNG; null when the cut will not encode. */
    private fun cut(page: Bitmap, box: LayoutBox): OfficePicture? {
        val left = (box.left * page.width).toInt().coerceIn(0, page.width - 1)
        val top = (box.top * page.height).toInt().coerceIn(0, page.height - 1)
        val right = (box.right * page.width).toInt().coerceIn(left + 1, page.width)
        val bottom = (box.bottom * page.height).toInt().coerceIn(top + 1, page.height)
        val picture = Bitmap.createBitmap(page, left, top, right - left, bottom - top)
        try {
            val out = ByteArrayOutputStream()
            if (!picture.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)) return null
            val png = out.toByteArray()
            // A photograph cut from a scan is camera grain that PNG cannot squeeze: as a JPEG it is a fraction of the size, as Word and
            // Lens embed it. Line art and text stay PNG, sharp, where the JPEG would not be much smaller.
            val lossy = ByteArrayOutputStream()
            if (picture.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, lossy) && lossy.size() * PHOTO_RATIO < png.size) {
                return OfficePicture(lossy.toByteArray(), picture.width, picture.height, jpeg = true)
            }
            return OfficePicture(png, picture.width, picture.height)
        } finally {
            if (picture !== page) picture.recycle()
        }
    }

    private companion object {
        /** PNG is lossless, so the quality is not used; the platform asks for a value anyway. */
        const val PNG_QUALITY = 100

        /** The quality a photographic figure is kept at. */
        const val JPEG_QUALITY = 90

        /** A figure is kept as a JPEG when the JPEG is less than a third of the PNG: a photograph, not line art. */
        const val PHOTO_RATIO = 3
    }
}
