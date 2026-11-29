// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The folder scheduled backups go to (FR-SND-013), as the few things a backup does there: make a file, list the backups, delete
 * one. The real one is a Storage Access Framework tree the person picked ([SafBackupFolder]).
 */
interface BackupFolder {
    /** True while the app still holds a persisted write grant on the folder. */
    fun isWritable(): Boolean

    /** Creates [name] and returns its id and a stream to fill, or null when the provider refused. */
    fun create(name: String): Pair<String, OutputStream>?

    /** The files in the folder, with their modified times. */
    fun list(): List<BackupFile>

    /** Removes [id]. A file that is already gone is not an error. */
    fun delete(id: String)

    /** A stream that reads [id] back, to check it was stored whole; null when the provider will not open it. */
    fun open(id: String): InputStream?

    /** Renames [id] to [name] and returns its id after (a provider may change it); null when the provider cannot rename. */
    fun rename(id: String, name: String): String?

    /** True when the provider says [id] can be renamed (R12b-012). */
    fun supportsRename(id: String): Boolean
}

/** A folder picked with ACTION_OPEN_DOCUMENT_TREE, whose grant the picker persisted. */
class SafBackupFolder(
    private val resolver: ContentResolver,
    private val treeUri: Uri,
) : BackupFolder {
    private val rootId: String = DocumentsContract.getTreeDocumentId(treeUri)
    private val root: Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)

    override fun isWritable(): Boolean =
        resolver.persistedUriPermissions.any { it.uri == treeUri && it.isWritePermission }

    // The stream is handed to the caller, who owns it and closes it (BackupMaker.write does): it is not left open here.
    @SuppressLint("Recycle")
    override fun create(name: String): Pair<String, OutputStream>? {
        val created = DocumentsContract.createDocument(resolver, root, MIME, name) ?: return null
        val output = resolver.openOutputStream(created) ?: run {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw IOException("The provider would not open $name")
        }
        return DocumentsContract.getDocumentId(created) to output
    }

    override fun list(): List<BackupFile> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val found = mutableListOf<BackupFile>()
        resolver.query(children, columns, Bundle(), null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                found += BackupFile(id = id, name = name, lastModified = if (cursor.isNull(2)) 0L else cursor.getLong(2))
            }
        }
        return found
    }

    override fun delete(id: String) {
        runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, id)) }
    }

    override fun open(id: String): InputStream? =
        resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(treeUri, id))

    override fun supportsRename(id: String): Boolean = runCatching {
        resolver.query(
            DocumentsContract.buildDocumentUriUsingTree(treeUri, id),
            arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
            null,
            null,
            null,
        )?.use { cursor ->
            cursor.moveToFirst() && !cursor.isNull(0) &&
                (cursor.getInt(0) and DocumentsContract.Document.FLAG_SUPPORTS_RENAME) != 0
        } ?: false
    }.getOrDefault(false)

    override fun rename(id: String, name: String): String? = runCatching {
        DocumentsContract.renameDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, id), name)
            ?.let(DocumentsContract::getDocumentId)
    }.getOrNull()

    companion object {
        /** A plain binary type, so no provider adds an extension of its own to the name. */
        const val MIME = "application/octet-stream"
    }
}
