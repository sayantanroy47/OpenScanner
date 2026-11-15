// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.mupdf.NativePdfReader

/**
 * The reader's native calls, as the document actor uses them.
 *
 * The seam exists for the tests: the actor's ordering, cancellation and caching are tested against a fake of this interface on
 * the host, where the native library cannot run. [JniPdfNative] is the one production implementation and forwards every call
 * to [NativePdfReader] unchanged.
 *
 * Calls for one handle come from one thread at a time; the document actor guarantees it. [abortCookie] is the exception: it is
 * safe from any thread, and it is how a render is stopped while the actor is busy with it.
 */
internal interface PdfNative {
    fun open(path: String): Long

    fun openDescriptor(fd: Int): Long

    fun authenticate(handle: Long, password: String): Boolean

    fun isOpen(handle: Long): Boolean

    fun lastError(handle: Long): String

    fun close(handle: Long)

    fun pageCount(handle: Long): Int

    fun pageSize(handle: Long, index: Int): FloatArray

    fun needsPassword(handle: Long): Boolean

    fun pageLabel(handle: Long, index: Int): String

    fun outline(handle: Long): Array<Any?>

    fun links(handle: Long, index: Int): Array<Any?>

    fun displayList(handle: Long, index: Int): Long

    /**
     * The display list of [index] recorded under [cookie], which [abortCookie] stops part-way; 0 when it was stopped or cannot be read.
     * A fake that cannot be stopped uses the plain recording.
     */
    fun displayListCancellable(handle: Long, index: Int, cookie: Long): Long = displayList(handle, index)

    fun dropDisplayList(handle: Long, list: Long)

    /** About how many bytes [list] holds, for the cache budget (R06b-012); 0 when unknown, which a fake keeps. */
    fun displayListBytes(handle: Long, list: Long): Long = 0L

    fun newCookie(): Long

    fun abortCookie(cookie: Long)

    fun freeCookie(cookie: Long)

    fun renderTile(
        handle: Long,
        list: Long,
        cookie: Long,
        scale: Float,
        tileX: Int,
        tileY: Int,
        width: Int,
        height: Int,
    ): ByteArray?

    fun pageText(handle: Long, index: Int): Array<Any?>
}

/** The production seam: every call goes straight to the JNI surface. */
internal object JniPdfNative : PdfNative {
    override fun open(path: String): Long = NativePdfReader.open(path)

    override fun openDescriptor(fd: Int): Long = NativePdfReader.openDescriptor(fd)

    override fun authenticate(handle: Long, password: String): Boolean = NativePdfReader.authenticate(handle, password)

    override fun isOpen(handle: Long): Boolean = NativePdfReader.isOpen(handle)

    override fun lastError(handle: Long): String = NativePdfReader.lastError(handle)

    override fun close(handle: Long) = NativePdfReader.close(handle)

    override fun pageCount(handle: Long): Int = NativePdfReader.pageCount(handle)

    override fun pageSize(handle: Long, index: Int): FloatArray = NativePdfReader.pageSize(handle, index)

    override fun needsPassword(handle: Long): Boolean = NativePdfReader.needsPassword(handle)

    override fun pageLabel(handle: Long, index: Int): String = NativePdfReader.pageLabel(handle, index)

    override fun outline(handle: Long): Array<Any?> = NativePdfReader.outline(handle)

    override fun links(handle: Long, index: Int): Array<Any?> = NativePdfReader.links(handle, index)

    override fun displayList(handle: Long, index: Int): Long = NativePdfReader.displayList(handle, index)

    override fun displayListCancellable(handle: Long, index: Int, cookie: Long): Long =
        NativePdfReader.displayListCancellable(handle, index, cookie)

    override fun dropDisplayList(handle: Long, list: Long) = NativePdfReader.dropDisplayList(handle, list)

    override fun displayListBytes(handle: Long, list: Long): Long = NativePdfReader.displayListBytes(handle, list)

    override fun newCookie(): Long = NativePdfReader.newCookie()

    override fun abortCookie(cookie: Long) = NativePdfReader.abortCookie(cookie)

    override fun freeCookie(cookie: Long) = NativePdfReader.freeCookie(cookie)

    override fun renderTile(
        handle: Long,
        list: Long,
        cookie: Long,
        scale: Float,
        tileX: Int,
        tileY: Int,
        width: Int,
        height: Int,
    ): ByteArray? = NativePdfReader.renderTile(handle, list, cookie, scale, tileX, tileY, width, height)

    override fun pageText(handle: Long, index: Int): Array<Any?> = NativePdfReader.pageText(handle, index)
}
