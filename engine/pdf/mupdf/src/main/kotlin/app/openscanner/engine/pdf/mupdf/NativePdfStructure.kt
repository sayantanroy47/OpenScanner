// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

/**
 * The JNI surface of the structure editor (bookmarks, page labels, invisible text), in mupdf_structure_jni.c; everything above
 * it is Kotlin. It is separate from [NativePdfEditor], which carries the page tools and the signature editor.
 *
 * An editor is a handle over one file: [open] reads it, the edits change it in memory, [saveIncremental] appends the changes
 * to that same file, and [close] frees the handle. A handle is used from one thread at a time. Functions that can fail return 0
 * for success and a negative number otherwise, with the message in [lastError]; [open] returns 0 only when MuPDF cannot start,
 * and [pageCount] returns -1 for a file it cannot read.
 */
internal object NativePdfStructure {
    init {
        System.loadLibrary("os_pdf")
    }

    @JvmStatic external fun open(path: String): Long

    @JvmStatic external fun close(handle: Long)

    @JvmStatic external fun lastError(handle: Long): String

    /** The number of pages, or -1 when the file cannot be read. */
    @JvmStatic external fun pageCount(handle: Long): Int

    /** True when the file cannot be read until a password is given (R10c-011). */
    @JvmStatic external fun needsPassword(handle: Long): Boolean

    /** Tries [password] on the file; true when it opens it. */
    @JvmStatic external fun authenticate(handle: Long, password: String): Boolean

    /** True when the file is encrypted, whether or not it needs a password to open. */
    @JvmStatic external fun encrypted(handle: Long): Boolean

    /** Makes the shared text font inside the document; call once, before the first [addTextLayer]. */
    @JvmStatic external fun makeFont(
        handle: Long,
        program: ByteArray,
        cidToGid: ByteArray,
        toUnicode: ByteArray,
        zeroWidth: IntArray,
    ): Int

    /** Adds [content], an invisible text stream drawn with `/OSF1`, to page [pageIndex]. */
    @JvmStatic external fun addTextLayer(handle: Long, pageIndex: Int, content: ByteArray): Int

    /**
     * Replaces the bookmark tree. [titles] are UTF-8, [pages] each entry's page or -1, and [links] the tree as six runs of
     * `count` (parent, previous, next, first, last, descendants) followed by the top level's first, last and count.
     */
    @JvmStatic external fun setOutline(handle: Long, titles: Array<ByteArray>, pages: IntArray, links: IntArray): Int

    /**
     * Replaces the page labels: for each range, the page it starts on, its style code (0 for none, otherwise D, R, r, A or a),
     * its UTF-8 prefix, and the number its first page takes.
     */
    @JvmStatic external fun setPageLabels(
        handle: Long,
        pages: IntArray,
        styles: IntArray,
        prefixes: Array<ByteArray>,
        starts: IntArray,
    ): Int

    /**
     * The page label ranges of the document, as `[IntArray starts, IntArray styles, Array<String> prefixes, IntArray firsts]`, or
     * an empty array when there are none or the document cannot be read.
     */
    @JvmStatic external fun readPageLabels(handle: Long): Array<Any?>

    /** Appends the changes to the file the editor was opened from. */
    @JvmStatic external fun saveIncremental(handle: Long): Int
}
