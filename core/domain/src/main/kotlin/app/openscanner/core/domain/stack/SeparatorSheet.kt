// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

/**
 * The picture of a separator sheet (M1 1.16-03): what the person prints and slips between the documents of a stack.
 *
 * Three black bars near the top (the patch-T mark, [PatchT]), a large QR code reading `OS:SEP` in the middle, and when the
 * next document has a number, a second, smaller code under it reading `ASN<number>`. Either mark alone makes the sheet a
 * separator, so a print that loses one to a fold or a smudge still works; both are drawn so that a photograph that is a
 * little tilted or soft still reads.
 *
 * It is a plain grey raster (0 black, 255 white), so it can be drawn on the page by anything, and it is the same code the
 * reader is tested against.
 */
object SeparatorSheet {
    /** The share of the page width the separator code takes, with its quiet zone. */
    private const val CODE_SHARE = 0.46f
    private const val ASN_SHARE = 0.22f
    private const val QUIET_MODULES = 4

    const val BAR_LEFT = 0.15f
    const val BAR_RIGHT = 0.85f

    /** A grey raster of [width] x [height], row by row. */
    fun render(width: Int, height: Int, asn: Long? = null): ByteArray {
        require(width >= MIN_WIDTH && height >= MIN_HEIGHT) {
            "A separator sheet needs at least ${MIN_WIDTH}x$MIN_HEIGHT"
        }
        val pixels = ByteArray(width * height) { WHITE }

        // Three bars, each as thick as the gap between them, starting 4% down.
        val unit = (height / BAR_UNITS).coerceAtLeast(1)
        val top = (height * TOP_MARGIN).toInt()
        val left = (width * BAR_LEFT).toInt()
        val right = (width * BAR_RIGHT).toInt()
        for (bar in 0 until PatchT.BARS) {
            val y0 = top + bar * 2 * unit
            for (y in y0 until (y0 + unit).coerceAtMost(height)) {
                for (x in left until right) pixels[y * width + x] = BLACK
            }
        }

        drawCode(pixels, width, height, SeparatorReader.SEPARATOR_PAYLOAD, centreY = 0.52f, share = CODE_SHARE)
        if (asn != null) {
            drawCode(pixels, width, height, SeparatorReader.asnLabel(asn), centreY = 0.82f, share = ASN_SHARE)
        }
        return pixels
    }

    private fun drawCode(pixels: ByteArray, width: Int, height: Int, text: String, centreY: Float, share: Float) {
        val code = QrEncoder.encode(text, QrEncoder.Ecc.Q)
        val modules = code.size + 2 * QUIET_MODULES
        val scale = ((width * share) / modules).toInt().coerceAtLeast(1)
        val side = modules * scale
        val x0 = (width - side) / 2
        val y0 = (height * centreY - side / 2f).toInt().coerceIn(0, (height - side).coerceAtLeast(0))
        for (my in 0 until code.size) {
            for (mx in 0 until code.size) {
                if (!code[mx, my]) continue
                val px = x0 + (mx + QUIET_MODULES) * scale
                val py = y0 + (my + QUIET_MODULES) * scale
                for (dy in 0 until scale) {
                    for (dx in 0 until scale) {
                        if (py + dy < height && px + dx < width) pixels[(py + dy) * width + px + dx] = BLACK
                    }
                }
            }
        }
    }

    private const val WHITE: Byte = -1
    private const val BLACK: Byte = 0
    private const val BAR_UNITS = 36
    private const val TOP_MARGIN = 0.04f
    private const val MIN_WIDTH = 200
    private const val MIN_HEIGHT = 280
}
