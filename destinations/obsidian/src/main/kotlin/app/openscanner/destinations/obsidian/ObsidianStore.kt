// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.obsidian

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import app.openscanner.feature.sendto.api.FolderUnavailableException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** A file or folder in the vault, as the store reports it. */
internal data class ObsidianFile(
    val id: String,
    val name: String,
    val size: Long,
    /** True for a folder. A folder and a file can share a name, so a lookup for a folder must check this. */
    val directory: Boolean = false,
)

/**
 * The vault folder the person chose, as a place folders and files can be made, listed and checked (FR-SND-015).
 *
 * An interface so the writer's rules are tested without a document provider. [SafObsidianStore] is the Storage Access Framework
 * implementation the app uses. Ids are the provider's own, and are only meaningful to the store that gave them.
 */
internal interface ObsidianStore {
    /** The id of the folder the person picked: the vault, or a folder inside it. */
    val root: String

    /** The folder called [name] under [parent], made when it is not there yet. */
    fun folder(parent: String, name: String): String

    /** The files called [name] directly under [parent]. */
    fun filesNamed(parent: String, name: String): List<ObsidianFile>

    /** Every file directly under [parent], for finding a copy the vault renamed to avoid a clash. */
    fun listAll(parent: String): List<ObsidianFile>

    /** Gives the file [id] the name [name]. Returns false when the vault refuses. */
    fun rename(id: String, name: String): Boolean

    /** Creates a file called [name] under [parent] and fills it through [write]. Null when the provider would not create it. */
    fun create(parent: String, name: String, mimeType: String, write: (OutputStream) -> Unit): ObsidianFile?

    /** The size the provider reports for [id] now, or null. */
    fun sizeOf(id: String): Long?

    /** The SHA-256 of the file's bytes as they are read back, or null. */
    fun hashOf(id: String): String?

    /** Removes [id]. A file that is already gone is not an error. */
    fun delete(id: String)
}

/**
 * A vault folder reached through the tree URI the person picked (ACTION_OPEN_DOCUMENT_TREE). The permission is persisted by the setup
 * screen, so this needs only the URI. A revoked grant surfaces as a [SecurityException], which the writer reports as a permission
 * the person must restore.
 */
internal class SafObsidianStore(
    private val resolver: ContentResolver,
    private val treeUri: Uri,
) : ObsidianStore {
    override val root: String = DocumentsContract.getTreeDocumentId(treeUri)

    /**
     * Runs a call that asks the provider about the vault. A provider that no longer has the vault or its folder (a removed SD card) says
     * so by a missing file, which is [FolderUnavailableException] rather than a write that can be retried.
     */
    private fun <T> reaching(call: () -> T): T = try {
        call()
    } catch (missing: FileNotFoundException) {
        throw FolderUnavailableException(missing)
    }

    override fun folder(parent: String, name: String): String {
        // Only a directory is the folder: a file the person kept under the same name is not a parent to write into.
        listAll(parent).firstOrNull { it.directory && it.name == name }?.let { return it.id }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parent)
        val created = reaching { DocumentsContract.createDocument(resolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, name) }
            ?: throw IOException("The provider would not make the folder $name")
        return DocumentsContract.getDocumentId(created)
    }

    override fun filesNamed(parent: String, name: String): List<ObsidianFile> = listAll(parent).filter { it.name == name }

    override fun listAll(parent: String): List<ObsidianFile> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parent)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val found = mutableListOf<ObsidianFile>()
        // A folder that is there always answers with a cursor, even an empty one; no cursor means the provider cannot find it.
        val listing = reaching { query(children, columns) } ?: throw FolderUnavailableException()
        listing.use { cursor ->
            while (cursor.moveToNext()) {
                val childName = cursor.getString(1) ?: continue
                found += ObsidianFile(
                    id = cursor.getString(0),
                    name = childName,
                    size = if (cursor.isNull(2)) -1L else cursor.getLong(2),
                    directory = cursor.getString(3) == DocumentsContract.Document.MIME_TYPE_DIR,
                )
            }
        }
        return found
    }

    override fun rename(id: String, name: String): Boolean {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
        return runCatching { DocumentsContract.renameDocument(resolver, uri, name) }.getOrNull() != null
    }

    override fun create(parent: String, name: String, mimeType: String, write: (OutputStream) -> Unit): ObsidianFile? {
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parent)
        val created = reaching { DocumentsContract.createDocument(resolver, parentUri, mimeType, name) } ?: return null
        try {
            val output = resolver.openOutputStream(created) ?: throw IOException("The provider would not open $name")
            output.use(write)
        } catch (failure: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw failure
        }
        val id = DocumentsContract.getDocumentId(created)
        // The provider may have changed the name it was asked for (it adds an extension it needs): the file is recorded under the name it has.
        return ObsidianFile(id = id, name = nameOf(created) ?: name, size = sizeOf(id) ?: -1L)
    }

    private fun nameOf(uri: Uri): String? =
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), Bundle(), null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }

    override fun sizeOf(id: String): Long? {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
        return query(uri, arrayOf(OpenableColumns.SIZE))?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }
    }

    override fun hashOf(id: String): String? {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
        return resolver.openInputStream(uri)?.use { sha256Hex(it) }
    }

    override fun delete(id: String) {
        DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, id))
    }

    private fun query(uri: Uri, columns: Array<String>): Cursor? = resolver.query(uri, columns, Bundle(), null)

    companion object {
        /** The display name of the folder a tree URI points at, which is the vault's name by default. */
        fun displayNameOf(resolver: ContentResolver, treeUri: Uri): String? {
            val root = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
            return resolver.query(root, arrayOf(OpenableColumns.DISPLAY_NAME), Bundle(), null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }
    }
}

/** The SHA-256 of everything [input] holds, as lower-case hex. */
internal fun sha256Hex(input: InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(BUFFER_BYTES)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** The SHA-256 of [bytes], as lower-case hex. */
internal fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

private const val BUFFER_BYTES = 64 * 1024
