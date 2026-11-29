// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.drag

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import app.openscanner.app.OpenScannerApplication
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException
import java.io.OutputStream

/**
 * Serves what a drag carries out of the app (FR-UX-014): a document as its PDF, a page as its picture.
 *
 * The address is `content://<authority>/doc/<id>/<token>` or `/page/<documentId>/<pageId>/<token>` (see [DragOutPaths]). The file is made
 * when the receiving app opens it, not when the drag starts: the export runs in [openFile], and its bytes are streamed through a pipe, so
 * nothing is copied to a folder the drag does not own. The token is checked on every call, so only the dragged item is readable, and only
 * until the token expires.
 *
 * The provider is not exported. The read grant that the drag's flags give is the only way in.
 */
class DocumentDragProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun router(): DragOutRouter =
        // `context`, not `requireContext()`: that one is API 30, and the app runs from API 26. A provider has its context from
        // before onCreate, so it is never null here.
        (checkNotNull(context).applicationContext as OpenScannerApplication).container.dragOutRouter

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("A dragged item can only be read")
        val made = runBlocking { router().produce(uri.pathSegments) }
            ?: throw FileNotFoundException("Nothing is dragged under that address any more")
        return streamOf(made.file)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val described = runBlocking { router().describe(uri.pathSegments) } ?: return null
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
            addRow(arrayOf<Any?>(described.displayName, described.sizeBytes))
        }
    }

    override fun getType(uri: Uri): String? = runBlocking { router().describe(uri.pathSegments) }?.mimeType

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException("Read only")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read only")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read only")

    companion object {
        /** The authority is the package name followed by this, as the manifest declares it. */
        const val AUTHORITY_SUFFIX: String = ".dragout"

        /**
         * Streams [file] to a pipe on a short-lived thread. A reader that stops early ends the copy; the file is not touched. A copy that
         * fails is closed with an error rather than as a normal end, because a reader cannot tell a cut-short file from a whole one.
         */
        private fun streamOf(file: File): ParcelFileDescriptor {
            val pipe = ParcelFileDescriptor.createPipe()
            val read = pipe[0]
            val write = pipe[1]
            Thread({
                copyOrFail(file, ParcelFileDescriptor.AutoCloseOutputStream(write)) { write.closeWithError(it) }
            }, "drag-out-copy").apply { isDaemon = true }.start()
            return read
        }
    }
}

/** Copies the bytes of [file] to [out], and leaves [out] open. Pure, so the copy the provider streams is tested on the host. */
internal fun copyInto(file: File, out: OutputStream) {
    file.inputStream().use { input -> input.copyTo(out) }
}

/**
 * Copies [file] to [out] and closes [out] when the copy is whole; when it is not, [fail] gets the reason and [out] is left for the caller
 * to close with that error. Any [Throwable] counts, not only an [Exception]: a copy that dies on an error (out of memory) must still end
 * the pipe with an error, because a reader cannot tell a cut-short file from a whole one (A13c-002).
 */
internal fun copyOrFail(file: File, out: OutputStream, fail: (String) -> Unit) {
    try {
        copyInto(file, out)
        out.close()
    } catch (failure: Throwable) {
        fail(failure.message ?: "the drag copy failed")
    }
}
