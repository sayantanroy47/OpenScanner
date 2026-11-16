// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.model.PdfReadingTheme
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The colours of a rendered tile in a reading theme (M3 3.2, FR-VWR-006).
 *
 * **Night** inverts the page and keeps its pictures as they are: a picture is a box the page draws an image in, as the engine
 * reports it. A page that one picture covers almost entirely is a scan - paper, not a picture - so it is inverted like text, and
 * a scanned page reads dark rather than staying bright. **Sepia** warms the paper, and leaves pictures alone for the same reason.
 *
 * The rules are per pixel and depend only on the tile's bytes, the request and the page's boxes, so they are tested on the host.
 */
internal object ReadingPixels {
    /** A picture covering at least this share of its page is the page itself, a scan. */
    const val SCAN_SHARE = 0.85f

    /**
     * The pictures a theme leaves natural on a page: the boxes clipped to the page, with none when one of them is a scan. Empty
     * boxes are dropped.
     */
    fun naturalPictures(pictures: List<PdfRect>, pageWidth: Float, pageHeight: Float): List<PdfRect> {
        val pageArea = pageWidth * pageHeight
        if (pageArea <= 0f) return emptyList()
        val page = PdfRect(0f, 0f, pageWidth, pageHeight)
        val clipped = pictures.map { clip(it, page) }.filterNot { it.isEmpty }
        if (clipped.any { it.width * it.height >= SCAN_SHARE * pageArea }) return emptyList()
        return clipped
    }

    /** One flag per pixel of the tile, true where the pixel lies inside one of [pictures] (which are in points of the page). */
    fun pictureMask(width: Int, height: Int, request: TileRequest, pictures: List<PdfRect>): BooleanArray {
        val mask = BooleanArray(width * height)
        val scale = request.scale
        for (picture in pictures) {
            val left = floor(picture.left * scale - request.left).toInt().coerceIn(0, width)
            val top = floor(picture.top * scale - request.top).toInt().coerceIn(0, height)
            val right = ceil(picture.right * scale - request.left).toInt().coerceIn(0, width)
            val bottom = ceil(picture.bottom * scale - request.top).toInt().coerceIn(0, height)
            for (y in top until bottom) {
                val row = y * width
                for (x in left until right) mask[row + x] = true
            }
        }
        return mask
    }

    /**
     * The tile as [theme] draws it. Paper returns the tile itself; the other themes return a new tile, with the same size and
     * opaque pixels. [pageWidth] and [pageHeight] are the page in points; [pictures] are its picture boxes in points.
     *
     * With [inPlace] the pixels are changed in the tile's own bytes rather than in a copy, so the tile must not be drawn again
     * afterwards. The viewer draws each rendered tile once, and a page of text has no pictures to mask, so no mask is made for it.
     */
    fun render(
        theme: PdfReadingTheme,
        tile: RenderedTile,
        request: TileRequest,
        pageWidth: Float,
        pageHeight: Float,
        pictures: List<PdfRect>,
        inPlace: Boolean = false,
    ): RenderedTile {
        if (theme == PdfReadingTheme.PAPER) return tile
        val natural = naturalPictures(pictures, pageWidth, pageHeight)
        val mask = if (natural.isEmpty()) null else pictureMask(tile.width, tile.height, request, natural)
        val out = if (inPlace) tile.rgba else tile.rgba.copyOf()
        val count = tile.width * tile.height
        for (index in 0 until count) {
            if (mask != null && mask[index]) continue
            val at = index * BYTES_PER_PIXEL
            val r = out[at].toInt() and 0xFF
            val g = out[at + 1].toInt() and 0xFF
            val b = out[at + 2].toInt() and 0xFF
            when (theme) {
                PdfReadingTheme.NIGHT -> {
                    out[at] = (MAX - r).toByte()
                    out[at + 1] = (MAX - g).toByte()
                    out[at + 2] = (MAX - b).toByte()
                }

                PdfReadingTheme.SEPIA -> {
                    out[at] = sepiaRed(r, g, b).toByte()
                    out[at + 1] = sepiaGreen(r, g, b).toByte()
                    out[at + 2] = sepiaBlue(r, g, b).toByte()
                }

                PdfReadingTheme.PAPER -> {
                    Unit
                }
            }
        }
        return RenderedTile(tile.width, tile.height, out)
    }

    /** The red channel of a sepia pixel, the usual warm matrix, clamped to a byte. */
    fun sepiaRed(r: Int, g: Int, b: Int): Int = clampByte(0.393f * r + 0.769f * g + 0.189f * b)

    fun sepiaGreen(r: Int, g: Int, b: Int): Int = clampByte(0.349f * r + 0.686f * g + 0.168f * b)

    fun sepiaBlue(r: Int, g: Int, b: Int): Int = clampByte(0.272f * r + 0.534f * g + 0.131f * b)

    private fun clampByte(value: Float): Int = value.toInt().coerceIn(0, MAX)

    private fun clip(rect: PdfRect, page: PdfRect): PdfRect = PdfRect(
        left = max(rect.left, page.left),
        top = max(rect.top, page.top),
        right = min(rect.right, page.right),
        bottom = min(rect.bottom, page.bottom),
    )

    private const val BYTES_PER_PIXEL = 4
    private const val MAX = 255
}
