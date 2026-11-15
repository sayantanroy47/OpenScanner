// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.runtime.saveable.Saver
import java.io.OutputStream

/**
 * The file a save made, as the system named it: the name it was given, which the system changes when the name is taken ("rental.docx"
 * becomes "rental (1).docx"), and the folder it went to, or null when that folder cannot be named (DF1-023).
 */
internal data class SavedFile(val name: String, val folder: String?) {
    companion object {
        /** The saved file's name and folder, or null when the provider gives no name for [uri]. */
        fun of(resolver: ContentResolver, uri: Uri): SavedFile? {
            val name = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
            return SavedFile(name = name, folder = folderOf(documentId))
        }
    }
}

/**
 * The name of the folder a document is in, read from its document id: "primary:Download/rental.docx" is in "Download", and
 * "raw:/storage/emulated/0/Documents/x.pdf" in "Documents". Null when the id does not name a folder, such as a cloud provider's opaque id,
 * or a file at the top of the storage. Pure, so it is tested on the JVM.
 */
internal fun folderOf(documentId: String?): String? {
    val path = documentId?.substringAfter(':', missingDelimiterValue = "").orEmpty()
    return path.substringBeforeLast('/', missingDelimiterValue = "").substringAfterLast('/').ifBlank { null }
}

/**
 * The file a save writes to, as the system save dialog created it (ACTION_CREATE_DOCUMENT).
 *
 * The dialog creates the file the moment the person names it. A save that then fails leaves an empty file under that name, which
 * the person would find in their folder, so the file is deleted when the save ends in a failure. Only the file this screen was given
 * is deleted, and a provider that refuses the delete leaves the file as it is.
 */
internal class SaveDestination(private val resolver: ContentResolver, initial: Uri? = null) {
    private var created: Uri? = initial

    /** The stream the save writes to, for the file the dialog created; null when the provider will not open it. */
    fun open(uri: Uri): OutputStream? {
        val stream = resolver.openOutputStream(uri) ?: return null
        created = uri
        return stream
    }

    /**
     * Called with each new phase of the conversion: a failed or stopped save removes its file, and a save that ends in any other way
     * forgets it.
     */
    fun onPhase(phase: ConvertPhase) {
        if (phase is ConvertPhase.Failed || phase == ConvertPhase.Cancelled) {
            created?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
        }
        if (phase !is ConvertPhase.Working) created = null
    }

    companion object {
        /**
         * Keeps the file a save created across a rotation. The screen is built again when the device turns, and a destination made again
         * would not know the file, so a save that then failed would leave its half-written file in the person's folder.
         */
        fun saver(resolver: ContentResolver): Saver<SaveDestination, String> = Saver(
            save = { it.created?.toString().orEmpty() },
            restore = { text -> SaveDestination(resolver, initial = text.takeIf { it.isNotEmpty() }?.let(Uri::parse)) },
        )
    }
}
