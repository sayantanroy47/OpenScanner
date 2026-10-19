// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

/**
 * The JNI surface of the PDF writer; everything above it is Kotlin.
 *
 * A writer is a handle: [begin] makes one, pages are added to it, [save] writes the file, and [close] frees it. A handle is
 * used from one thread at a time. Every function that can fail returns 0 for success and a negative number otherwise, with
 * the message in [lastError].
 */
internal object NativePdf {
    init {
        System.loadLibrary("os_pdf")
    }

    @JvmStatic external fun version(): String

    /** A new, empty document; 0 when MuPDF could not start. */
    @JvmStatic external fun begin(): Long

    @JvmStatic external fun close(handle: Long)

    @JvmStatic external fun lastError(handle: Long): String

    /**
     * Makes the shared text font from its parts (see [GlyphlessFont]); call once, before the first text page.
     * [zeroWidth] is pairs of `first, last` codes that advance nothing.
     */
    @JvmStatic external fun makeTextFont(
        handle: Long,
        program: ByteArray,
        cidToGid: ByteArray,
        toUnicode: ByteArray,
        zeroWidth: IntArray,
    ): Int

    /**
     * Adds a page.
     *
     * @param kind 0 for a JPEG (`image` is the file, `components` its colour components), 1 for a bilevel bitmap
     *   (`image` is the rows, 1 = white).
     * @param content the page's content stream, which draws `/Im0` and, when [usesFont], the text in `/F1`.
     */
    @JvmStatic external fun addPage(
        handle: Long,
        kind: Int,
        image: ByteArray,
        widthPx: Int,
        heightPx: Int,
        components: Int,
        widthPt: Float,
        heightPt: Float,
        content: ByteArray,
        usesFont: Boolean,
    ): Int

    /** Attaches [data] as the file [name] of type [mime]; names must be given in sorted order (M1 1.23-03). */
    @JvmStatic external fun attach(handle: Long, name: String, mime: String, data: ByteArray): Int

    /** Writes the document to [destination]; [id] is the bytes written as the file's `/ID` (sixteen of them). */
    @JvmStatic external fun save(handle: Long, destination: String, title: String, id: ByteArray): Int
}
