// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

/**
 * The JNI surface of the PDF editor (M3 3.4, FR-SIG-004): pictures placed on the pages of an existing document.
 *
 * An editor is a handle over one file. [open] reads it, [addImage] places a picture and [save] writes the result; [close] frees
 * the handle. The functions return 0 for success and a negative number otherwise, with the message in [lastError]. A handle is
 * used from one thread at a time. The implementation is `mupdf_edit_jni.c`, which the same `os_pdf` library carries.
 */
internal object NativePdfEditor {
    init {
        System.loadLibrary("os_pdf")
    }

    /** An editor over the file at [path], or 0 when MuPDF could not start. A file MuPDF cannot read still gets a handle; see [pageCount]. */
    @JvmStatic external fun open(path: String): Long

    @JvmStatic external fun lastError(handle: Long): String

    /** The number of pages, or a negative number when the document could not be read ([lastError] says why). */
    @JvmStatic external fun pageCount(handle: Long): Int

    /**
     * Draws the PNG [png] over page [pageIndex]. The rectangle is in points from the page's top-left corner: [x0] and [y0] are its
     * top-left corner, [width] and [height] its size, and [degrees] turns it about its centre, clockwise.
     */
    @JvmStatic external fun addImage(
        handle: Long,
        pageIndex: Int,
        png: ByteArray,
        x0: Float,
        y0: Float,
        width: Float,
        height: Float,
        degrees: Float,
    ): Int

    /**
     * Draws the printable-ASCII line [text] in Helvetica inside the box ([x0], [y0], [width], [height]), turned by [degrees] about its
     * centre, in the colour [rgb] (0xRRGGBB). The text is sized to the box's height, as `mupdf_edit_jni.c` describes.
     */
    @JvmStatic external fun addText(
        handle: Long,
        pageIndex: Int,
        text: String,
        x0: Float,
        y0: Float,
        width: Float,
        height: Float,
        degrees: Float,
        rgb: Int,
    ): Int

    /**
     * Draws filled shapes over page [pageIndex] (A12a-011). [points] holds every shape's points in turn, two floats each, in the unit
     * square of the box; [counts] gives the number of points of each shape. The box ([x0], [y0], [width], [height]) is in points from
     * the page's top-left corner and turns by [degrees] about its centre, and the shapes are filled in [rgb] (0xRRGGBB).
     */
    @JvmStatic external fun addPaths(
        handle: Long,
        pageIndex: Int,
        points: FloatArray,
        counts: IntArray,
        x0: Float,
        y0: Float,
        width: Float,
        height: Float,
        degrees: Float,
        rgb: Int,
    ): Int

    /**
     * Writes the document to [destination]. [incremental] appends the changes to the file the editor was opened from, so
     * [destination] must be that same path; otherwise a complete new file is written.
     */
    @JvmStatic external fun save(handle: Long, destination: String, incremental: Boolean): Int

    @JvmStatic external fun close(handle: Long)
}
