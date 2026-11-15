// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import app.openscanner.core.presets.IdPhotoPreset
import app.openscanner.engine.imaging.PixelImage
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * The sheet a photograph is printed on (M1 1.20-02, FR-EDT-020): as many copies as fit on a 4 x 6 inch print or an A4 page,
 * each at its true size, with a thin line round each so they can be cut out.
 *
 * Photo shops print a 4 x 6 inch sheet; a home printer prints A4. The copies are laid in rows and columns inside a margin
 * the printer can reach, and the sheet is also tried with each copy turned a quarter turn, which fits another when the sheet
 * is the wrong shape for the photograph (a 4 x 6 sheet takes six 35 x 45 mm copies one way and eight the other).
 */
object PrintSheet {
    enum class Sheet(val widthMm: Float, val heightMm: Float) {
        FOUR_BY_SIX(101.6f, 152.4f),
        FIVE_BY_SEVEN(127f, 177.8f),
        A4(210f, 297f),
        LETTER(215.9f, 279.4f),
    }

    /** Where each copy goes, in pixels at the preset's resolution; [turned] is true when each is laid sideways. */
    class Layout(
        val sheetWidth: Int,
        val sheetHeight: Int,
        val turned: Boolean,
        val columns: Int,
        val rows: Int,
        val copyWidth: Int,
        val copyHeight: Int,
        val left: Int,
        val top: Int,
        val gap: Int,
    ) {
        val count: Int get() = columns * rows
    }

    /**
     * The arrangement of [preset]'s photograph that fits the most copies on [sheet], or null when not even one fits.
     *
     * Margins and gaps are tried from the roomy to the tight: a printer needs a margin and a pair of scissors a gap, but a photo
     * shop's 4 x 6 print is borderless and a square 2 x 2 inch photograph only gets six on it with no margin at all. The
     * roomiest setting that fits the most copies is the one used.
     */
    fun layout(preset: IdPhotoPreset, sheet: Sheet): Layout? {
        val perMm = preset.dpi / IdPhotoPreset.MM_PER_INCH
        val sheetW = (sheet.widthMm * perMm).roundToInt()
        val sheetH = (sheet.heightMm * perMm).roundToInt()
        var best: Layout? = null
        for ((marginMm, gapMm) in SPACINGS) {
            val margin = (marginMm * perMm).roundToInt()
            val gap = (gapMm * perMm).roundToInt()
            val upright = arrange(sheetW, sheetH, margin, gap, preset.widthPx, preset.heightPx, turned = false)
            val sideways = arrange(sheetW, sheetH, margin, gap, preset.heightPx, preset.widthPx, turned = true)
            val candidate = if (sideways != null &&
                (upright == null || sideways.count > upright.count)
            )
                sideways
            else
                upright
            if (candidate != null && candidate.count > (best?.count ?: 0)) best = candidate
        }
        return best
    }

    private fun arrange(
        sheetW: Int,
        sheetH: Int,
        margin: Int,
        gap: Int,
        copyW: Int,
        copyH: Int,
        turned: Boolean,
    ): Layout? {
        val usableW = sheetW - 2 * margin
        val usableH = sheetH - 2 * margin
        val columns = floor((usableW + gap).toFloat() / (copyW + gap)).toInt()
        val rows = floor((usableH + gap).toFloat() / (copyH + gap)).toInt()
        if (columns < 1 || rows < 1) return null
        val blockW = columns * copyW + (columns - 1) * gap
        val blockH = rows * copyH + (rows - 1) * gap
        // The block of copies is centred on the sheet.
        val left = (sheetW - blockW) / 2
        val top = (sheetH - blockH) / 2
        return Layout(sheetW, sheetH, turned, columns, rows, copyW, copyH, left, top, gap)
    }

    /** The sheet with [photo] laid out as [layout] says, on white, with a cut line round each copy. */
    fun render(photo: PixelImage, layout: Layout): PixelImage {
        val sheet = PixelImage.filled(layout.sheetWidth, layout.sheetHeight, WHITE, WHITE, WHITE)
        val copy = if (layout.turned) turn(photo) else photo
        for (row in 0 until layout.rows) {
            for (column in 0 until layout.columns) {
                val x0 = layout.left + column * (layout.copyWidth + layout.gap)
                val y0 = layout.top + row * (layout.copyHeight + layout.gap)
                for (y in 0 until layout.copyHeight) {
                    for (x in 0 until layout.copyWidth) {
                        val at = (y * copy.width + x) * PixelImage.CHANNELS
                        sheet.set(
                            x0 + x,
                            y0 + y,
                            copy.rgb[at].toInt() and 0xFF,
                            copy.rgb[at + 1].toInt() and 0xFF,
                            copy.rgb[at + 2].toInt() and 0xFF,
                        )
                    }
                }
                // With a gap the line sits in it, outside the photograph. Copies that touch (no gap) have no room for it, so the line
                // is drawn on the copy's own outer pixels: the two lines of neighbours then make one cut line between them.
                if (layout.gap > 0) {
                    outline(sheet, x0 - 1, y0 - 1, layout.copyWidth + 2, layout.copyHeight + 2)
                } else {
                    outline(sheet, x0, y0, layout.copyWidth, layout.copyHeight)
                }
            }
        }
        return sheet
    }

    /** The photograph turned a quarter turn clockwise. */
    private fun turn(photo: PixelImage): PixelImage {
        val out = PixelImage(photo.height, photo.width, ByteArray(photo.rgb.size))
        for (y in 0 until photo.height) {
            for (x in 0 until photo.width) {
                out.set(photo.height - 1 - y, x, photo.red(x, y), photo.green(x, y), photo.blue(x, y))
            }
        }
        return out
    }

    /** A one-pixel line of light grey: the cut line, outside the photograph so that it never touches it. */
    private fun outline(sheet: PixelImage, left: Int, top: Int, width: Int, height: Int) {
        fun dot(x: Int, y: Int) {
            if (x in 0 until sheet.width && y in 0 until sheet.height) sheet.set(x, y, LINE, LINE, LINE)
        }
        for (x in left until left + width) {
            dot(x, top)
            dot(x, top + height - 1)
        }
        for (y in top until top + height) {
            dot(left, y)
            dot(left + width - 1, y)
        }
    }

    /** Margin and gap in millimetres, from the roomiest to a borderless sheet with the copies touching. */
    private val SPACINGS = listOf(4f to 2f, 2f to 1f, 0f to 0f)
    private const val WHITE = 255
    private const val LINE = 170
}
