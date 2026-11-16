// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.pdf.ExternalPdfRepository
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.ImportScheduler
import app.openscanner.core.domain.importing.ImportStager
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.withContext

/** A descriptor the viewer reads a PDF through. The caller closes it once the document is open (M3 3.2, FR-VWR-008). */
interface ReadableDescriptor {
    val fd: Int

    fun close()
}

/**
 * The PDFs other apps shared with OpenScanner, read in place (M3 3.2, FR-VWR-008): the sender's grant is used to open the file,
 * the file is never copied unless the person asks for it, and what is remembered is only the address and its name.
 */
interface ExternalPdfs {
    /** The name the sender gave the file, or its address when there is no name. */
    suspend fun displayName(uri: String): String

    /** A descriptor for reading [uri], or null when the grant is gone or the address cannot be opened. */
    suspend fun open(uri: String): ReadableDescriptor?

    /** Keeps the grant past this visit, where the sender allowed it. True when it was kept. */
    suspend fun keepReadAccess(uri: String): Boolean

    /** Puts [uri] at the top of the recent list. */
    suspend fun remember(uri: String, displayName: String, readPersisted: Boolean)

    /**
     * Copies [uri] into the library through the import queue (FR-VWR-008: import is optional, and the person chose it). The result says
     * whether it was queued, and when not, why.
     */
    suspend fun addToLibrary(uri: String): AddToLibraryResult
}

/** What became of asking to copy an outside file into the library (A9b-X03). */
enum class AddToLibraryResult {
    /** The copy is in the import queue. */
    QUEUED,

    /** The phone had no room for the copy. */
    NO_SPACE,

    /** The file could not be read, so there was nothing to copy. */
    UNREADABLE,

    /** The file was copied, but the import queue did not take it. */
    NOT_QUEUED,
}

/** [ExternalPdfs] over the content resolver, the recent list and the import queue. */
@Inject
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
class ContentExternalPdfs(
    private val context: Context,
    private val recents: ExternalPdfRepository,
    private val stager: ImportStager,
    private val scheduler: ImportScheduler,
    private val dispatchers: AppDispatchers,
) : ExternalPdfs {
    override suspend fun displayName(uri: String): String = withContext(dispatchers.io) {
        val parsed = Uri.parse(uri)
        val fromProvider = runCatching {
            context.contentResolver.query(parsed, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        fromProvider?.takeIf { it.isNotBlank() }
            ?: parsed.lastPathSegment?.substringAfterLast('/')?.substringAfter("primary:")?.takeIf { it.isNotBlank() }
            ?: uri
    }

    override suspend fun open(uri: String): ReadableDescriptor? = withContext(dispatchers.io) {
        val descriptor = runCatching {
            context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")
        }.getOrNull() ?: return@withContext null
        object : ReadableDescriptor {
            override val fd: Int = descriptor.fd

            override fun close() {
                runCatching { descriptor.close() }
            }
        }
    }

    override suspend fun keepReadAccess(uri: String): Boolean = withContext(dispatchers.io) {
        // A grant that the sender did not make persistable refuses this, and a file address that is not content refuses it too.
        runCatching {
            context.contentResolver.takePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.isSuccess
    }

    override suspend fun remember(uri: String, displayName: String, readPersisted: Boolean) {
        recents.opened(uri, displayName, readPersisted)
    }

    override suspend fun addToLibrary(uri: String): AddToLibraryResult = withContext(dispatchers.io) {
        val batch = stager.stageAll(listOf(Uri.parse(uri)))
        when {
            batch.files.isEmpty() && batch.noSpace -> AddToLibraryResult.NO_SPACE
            batch.files.isEmpty() -> AddToLibraryResult.UNREADABLE
            scheduler.enqueue(ImportRequest(batch.files)) != null -> AddToLibraryResult.QUEUED
            else -> AddToLibraryResult.NOT_QUEUED
        }
    }
}
