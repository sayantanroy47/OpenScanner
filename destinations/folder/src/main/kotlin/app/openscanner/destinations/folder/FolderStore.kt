// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.folder

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import app.openscanner.core.common.sha256Hex
import app.openscanner.feature.sendto.api.FolderUnavailableException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream

/** A file in the chosen folder. */
data class FolderChild(
    /** The provider's id for the file, stable for as long as the file exists. */
    val id: String,
    /** The name the provider holds, which may differ from the one asked for when the provider renamed it to avoid a clash. */
    val name: String,
    val size: Long,
)

/**
 * The folder the person chose, as a place files can be created, listed and checked (FR-SND-003).
 *
 * An interface so the upload logic is tested without a document provider, and the Storage Access Framework is one
 * implementation: [SafFolderStore]. Everything here goes through the provider the person's folder belongs to, which is how a
 * Syncthing, Nextcloud or Paperless consume folder is written to.
 */
interface FolderStore {
    /** The files in the folder called [name]. */
    fun childrenNamed(name: String): List<FolderChild>

    /** Every file in this folder, for finding a copy the provider renamed to avoid a clash. */
    fun children(): List<FolderChild>

    /**
     * Creates a file called [name] and fills it through [write].
     *
     * Returns the file as the provider made it, or null when the provider refused to create one. A failure while writing removes
     * the partial file and throws.
     */
    fun create(name: String, mimeType: String, write: (OutputStream) -> Unit): FolderChild?

    /**
     * Gives the file [id] the name [name]. Returns false when the provider refuses. A Replace uses it to take the name of the new copy
     * once the old file is gone.
     */
    fun rename(id: String, name: String): Boolean

    /** The folder called [name] inside this one, made when it is not there yet, or null when the provider refuses to make it. */
    fun directory(name: String): FolderStore?

    /** The size the provider reports for [id] now, or null when it cannot be read. */
    fun sizeOf(id: String): Long?

    /** The SHA-256 of the file's bytes as they are read back now, or null when they cannot be read. */
    fun hashOf(id: String): String?

    /** Removes [id]. A file that is already gone is not an error. */
    fun delete(id: String)
}

/**
 * A folder reached through the Storage Access Framework tree the person picked (ACTION_OPEN_DOCUMENT_TREE).
 *
 * The permission is persisted by the screen that picks the folder, so this only needs the tree URI. A revoked permission
 * surfaces as a [SecurityException] from the resolver, which the uploader reports as a permission the person must restore.
 */
class SafFolderStore(
    private val resolver: ContentResolver,
    private val treeUri: Uri,
    /** The folder this store is over, when it is one inside the chosen tree; null for the chosen folder itself. */
    documentId: String? = null,
) : FolderStore {
    private val rootId: String = documentId ?: DocumentsContract.getTreeDocumentId(treeUri)
    private val root: Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)

    /**
     * A query in the O form, with the arguments in a Bundle. A device's DocumentsProvider answers either form, but the host tests'
     * provider (Robolectric) refuses the older five-argument one, so every query here goes through this one.
     */
    private fun query(uri: Uri, columns: Array<String>): Cursor? = resolver.query(uri, columns, Bundle(), null)

    /**
     * Runs a call that asks the provider about this folder. A provider that no longer has the folder (a removed SD card, a root that
     * is gone) says so by a missing file, and that is [FolderUnavailableException], which the uploader reports rather than retrying.
     */
    private fun <T> reaching(call: () -> T): T = try {
        call()
    } catch (missing: FileNotFoundException) {
        throw FolderUnavailableException(missing)
    }

    override fun childrenNamed(name: String): List<FolderChild> = children().filter { it.name == name }

    override fun children(): List<FolderChild> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val found = mutableListOf<FolderChild>()
        // A folder that is there always answers with a cursor, even an empty one; no cursor means the provider cannot find it.
        val listing = reaching { query(children, columns) } ?: throw FolderUnavailableException()
        listing.use { cursor ->
            while (cursor.moveToNext()) {
                val childName = cursor.getString(1) ?: continue
                found += FolderChild(
                    id = cursor.getString(0),
                    name = childName,
                    size = if (cursor.isNull(2)) -1L else cursor.getLong(2),
                )
            }
        }
        return found
    }

    override fun create(name: String, mimeType: String, write: (OutputStream) -> Unit): FolderChild? {
        val created = reaching { DocumentsContract.createDocument(resolver, root, mimeType, name) } ?: return null
        try {
            val output = resolver.openOutputStream(created) ?: throw IOException("The provider would not open $name")
            output.use(write)
        } catch (failure: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw failure
        }
        val id = DocumentsContract.getDocumentId(created)
        return FolderChild(id = id, name = displayNameOf(created) ?: name, size = sizeOf(id) ?: -1L)
    }

    override fun rename(id: String, name: String): Boolean {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
        return runCatching { DocumentsContract.renameDocument(resolver, uri, name) }.getOrNull() != null
    }

    override fun directory(name: String): FolderStore? {
        val existing = childDirectoryIdNamed(name)
        val id = existing
            ?: reaching { DocumentsContract.createDocument(resolver, root, DocumentsContract.Document.MIME_TYPE_DIR, name) }
                ?.let { DocumentsContract.getDocumentId(it) }
            ?: return null
        return SafFolderStore(resolver, treeUri, documentId = id)
    }

    /** The id of the folder called [name] directly under this one, or null when there is none. */
    private fun childDirectoryIdNamed(name: String): String? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        // Checked before a subfolder is made: a folder that is gone must not be taken for one that has no such subfolder yet.
        val listing = reaching { query(children, columns) } ?: throw FolderUnavailableException()
        listing.use { cursor ->
            while (cursor.moveToNext()) {
                val childName = cursor.getString(1) ?: continue
                if (childName == name && cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) return cursor.getString(0)
            }
        }
        return null
    }

    override fun sizeOf(id: String): Long? {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
        return query(uri, arrayOf(OpenableColumns.SIZE))?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }
    }

    override fun hashOf(id: String): String? {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
        return resolver.openInputStream(uri)?.use { it.sha256Hex() }
    }

    override fun delete(id: String) {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
        DocumentsContract.deleteDocument(resolver, uri)
    }

    private fun displayNameOf(uri: Uri): String? =
        query(uri, arrayOf(OpenableColumns.DISPLAY_NAME))?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
}
