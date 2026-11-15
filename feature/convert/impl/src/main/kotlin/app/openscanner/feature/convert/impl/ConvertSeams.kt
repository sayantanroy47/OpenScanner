// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import app.openscanner.core.domain.convert.PictureSink
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.ImportScheduler
import app.openscanner.core.domain.importing.ImportStager
import app.openscanner.core.domain.importing.StagedFile
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

/**
 * Copies files the person picked into the app (ADR-0014: the seam the screens depend on).
 *
 * A picker's grant lasts for the screen that asked, not for the work that follows, so a file is copied the moment it is
 * chosen. The app's import stager already does exactly that, and [StagerPickedFiles] is the one place the conversion
 * screens reach it. The interface exists so a ViewModel test can answer without a content resolver.
 */
interface PickedFiles {
    /** Copies [uris] in the order given. One that cannot be read is left out, and the rest are returned. */
    suspend fun copy(uris: List<Uri>): List<StagedFile>
}

/** The production [PickedFiles]: the import stager, which the import screen also uses. */
class StagerPickedFiles(private val stager: ImportStager) : PickedFiles {
    override suspend fun copy(uris: List<Uri>): List<StagedFile> = stager.stage(uris)
}

/**
 * Whether PDF to document shows a scanned PDF's recognised text to check before it writes the document (G-005, C4). Remembered
 * across sessions in the app's settings; an interface so the ViewModel can be tested without a settings file.
 */
interface ScannedTextChecks {
    /** True when the text is to be checked; the stored choice, or true when none is stored or it cannot be read. */
    suspend fun wanted(): Boolean

    /** Stores the choice; false when the write was refused, and the choice then lasts only while the screen is open. */
    suspend fun setWanted(wanted: Boolean): Boolean
}

/**
 * Queues the background import that turns a finished file into a library document. An interface so the Images to PDF
 * ViewModel can be tested with a queue that remembers what it was asked to import.
 */
interface ImportQueue {
    /** Queues [request] and returns the id to watch it by, or null when background work is unavailable. */
    fun enqueue(request: ImportRequest): UUID?
}

/** The production [ImportQueue]: the WorkManager scheduler the import screen uses. */
class SchedulerImportQueue(private val scheduler: ImportScheduler) : ImportQueue {
    override fun enqueue(request: ImportRequest): UUID? = scheduler.enqueue(request)
}

/**
 * Saves each picture of a PDF-to-pictures conversion into a folder the person chose with the system folder picker
 * (FR-CNV-002). Each file is created through the document provider, which may rename it when the name is taken, and the
 * provider's name is the one the person sees.
 */
class FolderPictureSink(private val resolver: ContentResolver, treeUri: Uri) : PictureSink {
    private val parent: Uri = DocumentsContract.buildDocumentUriUsingTree(
        treeUri,
        DocumentsContract.getTreeDocumentId(treeUri),
    )

    override fun create(name: String, mimeType: String): OutputStream? {
        val created = DocumentsContract.createDocument(resolver, parent, mimeType, name) ?: return null
        val stream = resolver.openOutputStream(created)
        if (stream == null) {
            // The provider made the file but will not open it: the empty file is removed rather than left in the person's folder.
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            return null
        }
        // A picture whose write fails part way is removed, so the folder never holds a truncated picture under the name the person sees.
        return object : FilterOutputStream(stream) {
            override fun write(b: Int) {
                try {
                    out.write(b)
                } catch (failed: IOException) {
                    runCatching { DocumentsContract.deleteDocument(resolver, created) }
                    throw failed
                }
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                try {
                    out.write(b, off, len)
                } catch (failed: IOException) {
                    runCatching { DocumentsContract.deleteDocument(resolver, created) }
                    throw failed
                }
            }
        }
    }
}
