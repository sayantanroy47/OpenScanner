// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

import java.io.File

/**
 * Draws the pages of a PDF as raw pixels, for the archival exports (FR-CNV-013).
 *
 * [DocumentRasterizer] hands back a JPEG, which is right for an import that is going to be enhanced anyway. An archival copy
 * has to keep what the page had, so this one returns the pixels themselves and leaves encoding to the caller, which writes
 * them losslessly (PNG) or into a TIFF.
 */
interface RgbPageRasterizer {
    /** The number of pages in [file], or 0 when it cannot be opened. */
    suspend fun pageCount(file: File): Int

    /**
     * Page [index] of [file] drawn at [dpi] as three-channel RGB, and no larger than [maxLongEdgePx] on its long side (0 for no
     * limit). Null when the page cannot be drawn.
     */
    suspend fun renderRgb(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RgbPage?

    /**
     * Runs [block] with an [RgbPageRenderer] over [file] that an implementation may keep open between pages, so a loop over many
     * pages parses the file once. The renderer is only valid inside [block], and draws one page at a time. The default opens the
     * file for every page, as [renderRgb] does.
     */
    suspend fun <T> withRgbPages(file: File, block: suspend (RgbPageRenderer) -> T): T =
        block(RgbPageRenderer { index, dpi, maxLongEdgePx -> renderRgb(file, index, dpi, maxLongEdgePx) })
}

/** Draws pages of one file that [RgbPageRasterizer.withRgbPages] holds; the same contract as [RgbPageRasterizer.renderRgb]. */
fun interface RgbPageRenderer {
    suspend fun renderRgb(index: Int, dpi: Int, maxLongEdgePx: Int): RgbPage?
}

/** A page's pixels: [width] by [height], three bytes a pixel (red, green, blue), row by row from the top. */
class RgbPage(
    val width: Int,
    val height: Int,
    val rgb: ByteArray,
) {
    init {
        require(width > 0 && height > 0) { "a page must have positive dimensions, got ${width}x$height" }
        require(rgb.size == width * height * CHANNELS) {
            "expected ${width * height * CHANNELS} bytes for ${width}x$height RGB, got ${rgb.size}"
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RgbPage) return false
        return width == other.width && height == other.height && rgb.contentEquals(other.rgb)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        return 31 * result + rgb.contentHashCode()
    }

    companion object {
        const val CHANNELS = 3
    }
}
