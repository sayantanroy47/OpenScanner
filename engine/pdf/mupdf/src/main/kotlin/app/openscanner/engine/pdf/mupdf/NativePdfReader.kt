// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

/** The JNI surface of the PDF reader: open a file, count and measure its pages, and read the words on a page. */
internal object NativePdfReader {
    init {
        System.loadLibrary("os_pdf")
    }

    /** A reader for the file; 0 when MuPDF could not start. Check [isOpen]: a file it cannot parse still gets a handle. */
    @JvmStatic external fun open(path: String): Long

    @JvmStatic external fun isOpen(handle: Long): Boolean

    @JvmStatic external fun lastError(handle: Long): String

    @JvmStatic external fun close(handle: Long)

    @JvmStatic external fun pageCount(handle: Long): Int

    /** The page's width and height in points. */
    @JvmStatic external fun pageSize(handle: Long, index: Int): FloatArray

    /**
     * The words on a page, as pairs: the text, then a `float[4]` of `x0, y0, x1, y1` in points from the top-left.
     */
    @JvmStatic external fun words(handle: Long, index: Int): Array<Any?>

    /**
     * Page [index] drawn at [dpi] (the long side capped at [maxEdge] pixels) as a JPEG of [quality]: `[byte[], width, height]`,
     * or an empty array when the page cannot be drawn.
     */
    @JvmStatic external fun renderJpeg(handle: Long, index: Int, dpi: Int, maxEdge: Int, quality: Int): Array<Any?>

    /**
     * Every file in the document's `EmbeddedFiles` tree, flattened in threes: the name (`String`), the media type (`String`, empty
     * when the stream has none) and the bytes (`ByteArray`). Empty when the document carries no files.
     */
    @JvmStatic external fun embeddedFiles(handle: Long): Array<Any?>
}
