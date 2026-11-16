// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.provider.impl

import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Point
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FolderId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

/**
 * The library as a documents provider (M7 7.5, FR-INT-003): one root, OpenScanner, with the library's folders and its PDFs.
 *
 * - Read-only. A write mode is refused, and nothing can be created, renamed or deleted from outside.
 * - Searchable, with recents. Thumbnails are the pages' own, and a PDF is exported on demand to a cache copy the system reads.
 * - Locked while the app lock is up. The root stays in the list, with a summary that says why it is empty, and every child query
 *   returns no rows with the same reason. The provider watches the lock and the library, and tells the system when either changes.
 *
 * The system calls a provider on a thread of its own, so the suspend reads are run to their end there. `onCreate` builds nothing; the
 * first query asks the application for the read service.
 */
class LibraryDocumentsProvider : DocumentsProvider() {
    private val watcher = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var watching = false

    /** The folders the system has listed, by their document ids, so a change refreshes each one that may be open. */
    private val listedFolders: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val locked = service()?.locked() ?: true
        return rootCursor(projection, locked)
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val row = when (val id = ProviderIds.parse(documentId)) {
            ProviderId.Root -> {
                ProviderRow(ProviderIds.ROOT, rootTitle(), ProviderIds.MIME_DIR, 0L, thumbnail = false)
            }

            is ProviderId.Folder -> {
                val service = readable() ?: throw FileNotFoundException(lockedInfo())
                val folder = blocking { service.folder(id.id) } ?: throw FileNotFoundException(documentId)
                ProviderRows.folder(folder)
            }

            is ProviderId.Doc -> {
                val service = readable() ?: throw FileNotFoundException(lockedInfo())
                val document = blocking { service.document(id.id) } ?: throw FileNotFoundException(documentId)
                ProviderRows.document(document)
            }

            null -> {
                throw FileNotFoundException(documentId)
            }
        }
        return documentCursor(projection, listOf(row), info = null)
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val folder: FolderId? = when (val parent = ProviderIds.parse(parentDocumentId)) {
            ProviderId.Root -> {
                null
            }

            is ProviderId.Folder -> {
                listedFolders += parentDocumentId
                parent.id
            }

            else -> {
                return documentCursor(projection, emptyList(), info = null)
            }
        }
        val service = service() ?: return documentCursor(projection, emptyList(), info = lockedInfo())
        val listing = ProviderRows.listing(locked = service.locked()) {
            blocking {
                val subfolders = service.childFolders(folder).map(ProviderRows::folder)
                val documents = service.childDocuments(folder).map(ProviderRows::document)
                subfolders + documents
            }
        }
        return documentCursor(projection, listing.rows, info = if (listing.locked) lockedInfo() else null)
    }

    override fun queryRecentDocuments(rootId: String?, projection: Array<out String>?): Cursor {
        val service = service() ?: return documentCursor(projection, emptyList(), info = lockedInfo())
        val listing = ProviderRows.listing(locked = service.locked()) {
            blocking { service.recent(RECENT_LIMIT).map(ProviderRows::document) }
        }
        return documentCursor(projection, listing.rows, info = if (listing.locked) lockedInfo() else null)
    }

    override fun querySearchDocuments(rootId: String?, query: String?, projection: Array<out String>?): Cursor {
        val text = query.orEmpty().trim()
        val service = service() ?: return documentCursor(projection, emptyList(), info = lockedInfo())
        val listing = ProviderRows.listing(locked = service.locked()) {
            blocking {
                if (text.isEmpty()) {
                    emptyList<ProviderRow>()
                } else {
                    service.findDocuments(text, SEARCH_LIMIT).map(ProviderRows::document)
                }
            }
        }
        return documentCursor(projection, listing.rows, info = if (listing.locked) lockedInfo() else null)
    }

    /** A read-only handle on the document's PDF. A write, or a read while the library is locked, is refused. */
    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode.any { it == 'w' || it == 't' || it == 'a' }) throw FileNotFoundException(READ_ONLY_MESSAGE)
        val service = readable() ?: throw FileNotFoundException(lockedInfo())
        val id = documentIdOf(documentId) ?: throw FileNotFoundException(documentId)
        val cache = context?.cacheDir ?: throw FileNotFoundException(documentId)
        val file = blocking { service.exportPdf(id, File(cache, CACHE_FOLDER)) } ?: throw FileNotFoundException(documentId)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun openDocumentThumbnail(documentId: String, sizeHint: Point?, signal: CancellationSignal?): AssetFileDescriptor {
        val service = readable() ?: throw FileNotFoundException(lockedInfo())
        val id = documentIdOf(documentId) ?: throw FileNotFoundException(documentId)
        val file = blocking { service.thumbnail(id) } ?: throw FileNotFoundException(documentId)
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return AssetFileDescriptor(descriptor, 0L, file.length())
    }

    /**
     * The read service the application provides, or null when it provides none. The first time it is asked for, the provider starts
     * watching the library and the lock, so the system is told when a list it shows has changed.
     */
    private fun service(): LibraryReadService? {
        val host = context?.applicationContext as? LibraryProviderHost ?: return null
        val service = host.libraryReadService
        watchChanges(service)
        return service
    }

    /** The read service, when the library may be read now. */
    private fun readable(): LibraryReadService? = service()?.takeUnless { it.locked() }

    private fun watchChanges(service: LibraryReadService) {
        synchronized(this) {
            if (watching) return
            watching = true
        }
        watcher.launch {
            service.changes().collect {
                val resolver = context?.contentResolver ?: return@collect
                val authority = authority()
                resolver.notifyChange(DocumentsContract.buildRootsUri(authority), null)
                resolver.notifyChange(DocumentsContract.buildChildDocumentsUri(authority, ProviderIds.ROOT), null)
                // A change does not say which folder it touched, so every folder the system has listed is told too.
                for (folder in listedFolders) {
                    resolver.notifyChange(DocumentsContract.buildChildDocumentsUri(authority, folder), null)
                }
                // Copies of documents that were deleted, trashed or marked sensitive are no longer needed.
                context?.cacheDir?.let { service.removeHiddenCopies(File(it, CACHE_FOLDER)) }
            }
        }
    }

    private fun authority(): String = "${context?.packageName.orEmpty()}.documents"

    private fun documentIdOf(documentId: String): DocumentId? = (ProviderIds.parse(documentId) as? ProviderId.Doc)?.id

    private fun rootTitle(): String = context?.getString(R.string.os_feature_provider_impl_root_title).orEmpty()

    private fun lockedInfo(): String = context?.getString(R.string.os_feature_provider_impl_locked).orEmpty()

    private fun rootCursor(projection: Array<out String>?, locked: Boolean): Cursor {
        val columns = columnsOf(projection, ROOT_COLUMNS)
        val cursor = MatrixCursor(columns, 1)
        cursor.addRow(columns.map { rootValue(it, locked) }.toTypedArray())
        return cursor
    }

    private fun rootValue(column: String, locked: Boolean): Any? = when (column) {
        DocumentsContract.Root.COLUMN_ROOT_ID, DocumentsContract.Root.COLUMN_DOCUMENT_ID -> ProviderIds.ROOT
        DocumentsContract.Root.COLUMN_FLAGS -> ROOT_FLAGS
        DocumentsContract.Root.COLUMN_ICON -> R.drawable.os_feature_provider_impl_ic_provider_root
        DocumentsContract.Root.COLUMN_TITLE -> rootTitle()
        DocumentsContract.Root.COLUMN_SUMMARY -> if (locked) lockedInfo() else null
        DocumentsContract.Root.COLUMN_MIME_TYPES -> ProviderIds.MIME_PDF
        else -> null
    }

    /** The cursor the system reads a listing from. [info] is the reason a listing is empty, when it is. */
    private fun documentCursor(projection: Array<out String>?, rows: List<ProviderRow>, info: String?): Cursor {
        val columns = columnsOf(projection, DOCUMENT_COLUMNS)
        val cursor = MatrixCursor(columns, rows.size)
        for (row in rows) {
            cursor.addRow(columns.map { documentValue(it, row) }.toTypedArray())
        }
        if (info != null) {
            cursor.extras = Bundle().apply { putString(DocumentsContract.EXTRA_INFO, info) }
        }
        return cursor
    }

    private fun documentValue(column: String, row: ProviderRow): Any? = when (column) {
        DocumentsContract.Document.COLUMN_DOCUMENT_ID -> row.documentId

        DocumentsContract.Document.COLUMN_DISPLAY_NAME -> row.displayName

        DocumentsContract.Document.COLUMN_MIME_TYPE -> row.mimeType

        DocumentsContract.Document.COLUMN_LAST_MODIFIED -> row.lastModified

        DocumentsContract.Document.COLUMN_FLAGS -> if (row.thumbnail) DocumentsContract.Document.FLAG_SUPPORTS_THUMBNAIL else 0

        // Null when unknown: the column is optional, and an empty size is better than a wrong one (A10-104).
        DocumentsContract.Document.COLUMN_SIZE -> row.sizeBytes

        else -> null
    }

    /** The columns asked for, or [default] when the system asked for none. */
    private fun columnsOf(projection: Array<out String>?, default: Array<String>): Array<String> =
        projection?.toList()?.takeIf { it.isNotEmpty() }?.toTypedArray() ?: default

    /** Runs a suspend read to its end on this thread. */
    private fun <T> blocking(block: suspend () -> T): T = runBlocking { block() }

    private companion object {
        /** Where a PDF is copied for the system to read; the cache is the system's to clear. */
        const val CACHE_FOLDER = "provider"
        const val RECENT_LIMIT = 50
        const val SEARCH_LIMIT = 50
        const val READ_ONLY_MESSAGE = "OpenScanner documents are read-only"

        val ROOT_FLAGS: Int = DocumentsContract.Root.FLAG_LOCAL_ONLY or
            DocumentsContract.Root.FLAG_SUPPORTS_RECENTS or
            DocumentsContract.Root.FLAG_SUPPORTS_SEARCH

        val ROOT_COLUMNS: Array<String> = arrayOf(
            DocumentsContract.Root.COLUMN_ROOT_ID,
            DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_TITLE,
            DocumentsContract.Root.COLUMN_SUMMARY,
            DocumentsContract.Root.COLUMN_FLAGS,
            DocumentsContract.Root.COLUMN_ICON,
            DocumentsContract.Root.COLUMN_MIME_TYPES,
        )

        val DOCUMENT_COLUMNS: Array<String> = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS,
            DocumentsContract.Document.COLUMN_SIZE,
        )
    }
}
