// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import java.io.File

/**
 * Turns the pages of a PDF, or of a multi-page image such as a TIFF, into pictures (M1 1.12-03, 1.12-04).
 *
 * This is how a file becomes a scan: each page is drawn at a resolution a scanner would have used and handed back as a JPEG,
 * and from there it is an ordinary page that the pipeline can crop, enhance and read. Text the PDF carries is ignored on
 * purpose - the page is treated as the picture it is, and OCR reads it the same way it reads a photograph.
 */
interface DocumentRasterizer {
    /** The number of pages in [file], or 0 when it cannot be opened. */
    suspend fun pageCount(file: File): Int

    /**
     * Why [file] cannot be read as pages, or null when it can. [pageCount] answers 0 for every failure, so a caller that has to say which
     * one (a password the file needs, or a file that is damaged) asks here. An implementation that cannot tell the reasons apart keeps
     * this default, which gives none (A4b-004, A5-019).
     */
    suspend fun openFailure(file: File): PdfOpenFailure? = null

    /**
     * Page [index] of [file] drawn at [dpi], and no larger than [maxLongEdgePx] on its long side, as a JPEG.
     *
     * The cap wins over the resolution: a poster-sized page at 300 dpi would be a bitmap no phone can hold.
     */
    suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage?

    /**
     * Runs [block] with a [PageRenderer] over [file] that an implementation may keep open between pages, so a loop over many pages
     * parses the file once instead of once a page (the isolated worker would otherwise reopen it for every page). The renderer is
     * only valid inside [block], and draws one page at a time. The default opens the file for every page, as [render] does.
     */
    suspend fun <T> withPages(file: File, block: suspend (PageRenderer) -> T): T =
        block(PageRenderer { index, dpi, maxLongEdgePx -> render(file, index, dpi, maxLongEdgePx) })

    /**
     * [withPages] for a file that needs [password] to open (R10c-011); the password is used to open the file and not kept. A renderer
     * whose file does not open draws every page as null. A rasterizer without passwords keeps this default, which opens without one.
     */
    suspend fun <T> withPages(file: File, password: String?, block: suspend (PageRenderer) -> T): T = withPages(file, block)
}

/** Draws pages of one file that [DocumentRasterizer.withPages] holds; the same contract as [DocumentRasterizer.render]. */
fun interface PageRenderer {
    suspend fun render(index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage?
}

/** A page drawn to a picture. */
class RasterizedPage(
    val jpeg: ByteArray,
    val widthPx: Int,
    val heightPx: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RasterizedPage) return false
        return jpeg.contentEquals(other.jpeg) && widthPx == other.widthPx && heightPx == other.heightPx
    }

    override fun hashCode(): Int {
        var result = jpeg.contentHashCode()
        result = 31 * result + widthPx
        result = 31 * result + heightPx
        return result
    }
}
