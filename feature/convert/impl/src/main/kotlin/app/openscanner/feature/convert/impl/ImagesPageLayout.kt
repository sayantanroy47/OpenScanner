// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import app.openscanner.core.domain.convert.ImagePageSize
import app.openscanner.core.domain.convert.PageMargin
import app.openscanner.core.domain.convert.PageOrientation
import kotlin.math.max
import kotlin.math.min

/** Where a picture sits on the composed page, as fractions of the page's width (left, width) and height (top, height). */
data class PictureBox(val left: Float, val top: Float, val width: Float, val height: Float)

/**
 * The page an Images to PDF conversion makes, as the preview draws it: the page's shape, the picture's box and the margin guides.
 *
 * Everything is a fraction, so the preview draws the same page at any size. The rules are the converter's: a fitted picture is centred
 * inside the margins at its own proportions, the page turns for [PageOrientation.AUTO] when the picture is wider than it is tall, and an
 * original-size page is the picture. [guideX] and [guideY] are the margin as fractions of the page; both are 0 when there is no margin.
 */
data class ImagesPageLayout(
    /** The page's width over its height. */
    val aspect: Float,
    val picture: PictureBox,
    val guideX: Float,
    val guideY: Float,
) {
    companion object {
        private const val POINTS_PER_MM = 72f / 25.4f

        /** A4 in millimetres, portrait; the converter's paper. */
        private val A4_MM = 210f to 297f

        /** US Letter in millimetres, portrait; the converter's paper. */
        private val LETTER_MM = 215.9f to 279.4f

        /** The layout of a [pictureWidth] by [pictureHeight] picture made into a page with these choices. */
        fun of(
            pageSize: ImagePageSize,
            orientation: PageOrientation,
            margin: PageMargin,
            pictureWidth: Int,
            pictureHeight: Int,
        ): ImagesPageLayout {
            val picW = max(1, pictureWidth).toFloat()
            val picH = max(1, pictureHeight).toFloat()
            if (pageSize == ImagePageSize.ORIGINAL) {
                return ImagesPageLayout(aspect = picW / picH, picture = PictureBox(0f, 0f, 1f, 1f), guideX = 0f, guideY = 0f)
            }
            val (portraitW, portraitH) = if (pageSize == ImagePageSize.A4) A4_MM else LETTER_MM
            val landscape = when (orientation) {
                PageOrientation.AUTO -> picW > picH
                PageOrientation.PORTRAIT -> false
                PageOrientation.LANDSCAPE -> true
            }
            val pageW = (if (landscape) portraitH else portraitW) * POINTS_PER_MM
            val pageH = (if (landscape) portraitW else portraitH) * POINTS_PER_MM
            val m = margin.points
            val areaW = pageW - 2 * m
            val areaH = pageH - 2 * m
            val scale = min(areaW / picW, areaH / picH)
            val drawW = picW * scale
            val drawH = picH * scale
            val left = m + (areaW - drawW) / 2f
            val top = m + (areaH - drawH) / 2f
            return ImagesPageLayout(
                aspect = pageW / pageH,
                picture = PictureBox(left / pageW, top / pageH, drawW / pageW, drawH / pageH),
                guideX = m / pageW,
                guideY = m / pageH,
            )
        }
    }
}
