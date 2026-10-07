// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

/**
 * The scan-PDF writer (ARD 10, ADR-0002).
 *
 * The interface exists so the writer can change without touching callers: v1.0 uses MuPDF behind it,
 * and Phase 13 replaces the prebuilt artifact with an in-tree build. Everything above this line -
 * the export pipeline, the share sheet, the size optimizer - talks to `PdfExporter` only.
 *
 * Every implementation must satisfy the same three properties, because they are what the acceptance
 * criteria measure:
 *
 * - pages are added one at a time, so at most one decoded page is in memory (spike S1);
 * - JPEG bytes are embedded unchanged (`DCTDecode`), so there is no generation loss;
 * - the output is deterministic for the same input, which keeps export caching and the golden-file
 *   size tests stable (MuPDF's reproducible option).
 */
interface PdfExporter {
    /**
     * Writes a PDF containing [pages] to [destination].
     *
     * @param textLayers one entry per page, or null when the export carries no searchable text. An
     *   empty list for a page means "this page has no text", which still embeds the glyphless font so
     *   the file's structure does not depend on whether OCR ran.
     */
    suspend fun write(
        destination: String,
        title: String,
        pages: List<PdfPageImage>,
        textLayers: List<List<PdfWord>>? = null,
    ): PdfWriteResult

    /** The engine's version, which is part of every render and export cache key (ARD 7.4). */
    val engineVersion: String
}

/** One page as the writer sees it: JPEG bytes plus the geometry the page should occupy. */
data class PdfPageImage(
    val jpeg: ByteArray,
    val widthPx: Int,
    val heightPx: Int,
    /** Page width in PDF points, already resolved from the paper preset or the pixel size. */
    val widthPt: Float,
    val heightPt: Float,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PdfPageImage) return false
        return jpeg.contentEquals(other.jpeg) &&
            widthPx == other.widthPx &&
            heightPx == other.heightPx &&
            widthPt == other.widthPt &&
            heightPt == other.heightPt
    }

    override fun hashCode(): Int {
        var result = jpeg.contentHashCode()
        result = 31 * result + widthPx
        result = 31 * result + heightPx
        result = 31 * result + widthPt.hashCode()
        result = 31 * result + heightPt.hashCode()
        return result
    }
}

/**
 * One recognised word for the invisible text layer (FR-OCR-004).
 *
 * The boxes are in page-relative units, `[0, 1]` from the top-left, so an exporter can place the
 * text without knowing the page's pixel or point size.
 */
data class PdfWord(
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** 0-1; below a threshold an exporter may drop the word rather than write nonsense. */
    val confidence: Float = 1f,
)

sealed interface PdfWriteResult {
    data class Written(val path: String, val sizeBytes: Long) : PdfWriteResult

    data class Failed(val reasonKey: String, val cause: Throwable? = null) : PdfWriteResult
}
