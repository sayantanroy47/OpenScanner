// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.importing.ImportFormat
import app.openscanner.core.domain.importing.ImportSniffer
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.ZoneId
import java.util.UUID

/**
 * A scan that found something to import: the job it belongs to, the name of the folder or ZIP, and what it holds.
 *
 * [plan] leaves out the files an earlier import already brought in ([alreadyImported] of them, R12b-013); [everything] is the plan
 * with them, for "Import these again" (a document deleted since must be importable again). Null when nothing was left out.
 */
data class ScanJob(
    val jobId: String,
    val sourceName: String,
    val plan: MigrationPlan,
    val alreadyImported: Int = 0,
    val everything: MigrationPlan? = null,
) {
    /** The job with the files already imported put back, so they are imported again. */
    fun includingImported(): ScanJob = everything?.let { copy(plan = it, alreadyImported = 0, everything = null) } ?: this
}

/** Why a folder or ZIP could not be scanned at all. Some files may still be fine; these say the whole source cannot be taken. */
enum class ScanProblem {
    /** The folder or ZIP could not be opened. */
    UNREADABLE,

    /** Nothing in it is a PDF, a picture or a file the importer can account for. */
    NOTHING_FOUND,
    TOO_MANY_FILES,
    ZIP_TOO_MANY_ENTRIES,
    ZIP_TOO_LARGE,
    ZIP_ENTRY_TOO_LARGE,
    ZIP_RATIO_TOO_HIGH,

    /** The phone has too little free space to unpack the ZIP. Nothing was written past the margin. */
    NO_SPACE,
}

/** The result of scanning: a [ScanJob], or the [ScanProblem] that stopped it. */
sealed interface ScanResult {
    data class Found(val job: ScanJob) : ScanResult

    data class Refused(val problem: ScanProblem) : ScanResult
}

/**
 * Looks through a folder the person chose, or a ZIP, for scans to import (FR-LIB-018).
 *
 * The walk reads only what it must: each file's name, size and time from the provider, and its first bytes to know whether it
 * is a PDF or a picture, because the bytes are the authority. A ZIP is extracted under [ZipLimits] into the job's folder, since a
 * ZIP cannot be read at random. Everything runs off the main thread, and nothing is imported here.
 */
@SingleIn(AppScope::class)
@Inject
class MigrationScanner(
    private val context: Context,
    private val dispatchers: AppDispatchers,
) {
    private val store = MigrationStore(File(context.filesDir, "migration"))
    private val labels = ResourceMigrationLabels(context)
    private val imported = ImportedSources(File(context.filesDir, ImportedSources.DIR))

    /** Removes the files of scans that were looked through and abandoned ([MigrationStore.sweepStale]), off the main thread. */
    suspend fun sweepAbandoned(): Unit = withContext(dispatchers.io) { store.sweepStale(System.currentTimeMillis()) }

    /** Scans the folder [treeUri] names, and keeps the grant so the import can read it later. */
    suspend fun scanTree(treeUri: Uri): ScanResult = withContext(dispatchers.io) {
        val resolver = context.contentResolver
        // A grant that survives a restart, so a worker started later can still read the files. Refused grants are not fatal here.
        runCatching { resolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val jobId = UUID.randomUUID().toString()
        store.sweep(keep = jobId)
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val sourceName = displayNameOf(DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)) ?: DEFAULT_SOURCE
        val files = ArrayList<ScannedFile>()
        val tooDeep = ArrayList<SkippedFile>()
        try {
            walk(resolver, treeUri, rootId, folder = "", depth = 0, out = files, tooDeep = tooDeep)
        } catch (tooMany: TooManyFiles) {
            return@withContext ScanResult.Refused(ScanProblem.TOO_MANY_FILES)
        } catch (unreadable: IOException) {
            return@withContext ScanResult.Refused(ScanProblem.UNREADABLE)
        } catch (denied: SecurityException) {
            return@withContext ScanResult.Refused(ScanProblem.UNREADABLE)
        }
        found(jobId, sourceName, files, extraSkipped = tooDeep)
    }

    /** Scans the ZIP [zipUri]: its entries are extracted into the job's folder under [ZipLimits], then looked through like a folder. */
    suspend fun scanZip(zipUri: Uri): ScanResult = withContext(dispatchers.io) {
        val resolver = context.contentResolver
        val jobId = UUID.randomUUID().toString()
        store.sweep(keep = jobId)
        val sourceName = displayNameOf(zipUri)?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: DEFAULT_SOURCE
        val extraction = try {
            val input = resolver.openInputStream(zipUri) ?: return@withContext ScanResult.Refused(ScanProblem.UNREADABLE)
            // The extraction stops when the scan is cancelled (the person left the screen), rather than running to the end of the ZIP.
            val job = coroutineContext.job
            input.use {
                ZipExtraction.extract(it, store.sourceDir(jobId), ZipLimits(), accept = ::wanted, checkCancelled = { job.ensureActive() })
            }
        } catch (cancelled: CancellationException) {
            // Stopped part way: what was extracted so far is removed now, not left for the sweep.
            store.delete(jobId)
            throw cancelled
        } catch (refused: ZipRefusedException) {
            store.delete(jobId)
            return@withContext ScanResult.Refused(problemOf(refused))
        } catch (unreadable: IOException) {
            // A damaged ZIP (a bad CRC or deflate stream is a ZipException), a full disk, or a failed read: none of it can be
            // imported, and what was written is removed rather than left for the sweep.
            store.delete(jobId)
            return@withContext ScanResult.Refused(ScanProblem.UNREADABLE)
        } catch (denied: SecurityException) {
            // The grant to the ZIP was lost, so the content URI cannot be opened.
            store.delete(jobId)
            return@withContext ScanResult.Refused(ScanProblem.UNREADABLE)
        }
        val now = System.currentTimeMillis()
        val files = extraction.files.map { extracted ->
            ScannedFile(
                folder = extracted.path.substringBeforeLast('/', missingDelimiterValue = ""),
                name = extracted.path.substringAfterLast('/'),
                locator = extracted.file.absolutePath,
                sizeBytes = extracted.sizeBytes,
                modifiedMillis = if (extracted.modifiedMillis > 0) extracted.modifiedMillis else now,
                format = sniff { extracted.file.inputStream() },
                // The entry's own path and time, not the extracted copy's, which change with every look (R12b-013).
                fingerprint = ImportedSources.ofZipEntry(extracted.path, extracted.sizeBytes, extracted.modifiedMillis),
            )
        }
        val extraSkipped = extraction.skipped.map { skipped ->
            SkippedFile(
                name = skipped.name.substringAfterLast('/'),
                folder = skipped.name.substringBeforeLast('/', missingDelimiterValue = ""),
                reason = when (skipped.reason) {
                    ZipSkipReason.UNSAFE_PATH -> SkipReason.UNSAFE_PATH
                    ZipSkipReason.DAMAGED -> SkipReason.UNREADABLE
                    ZipSkipReason.UNSUPPORTED -> SkipReason.UNSUPPORTED_FORMAT
                },
            )
        }
        found(jobId, sourceName, files, extraSkipped)
    }

    /**
     * Builds the plan from what was found, and deletes the job's files when there is nothing to import. Files an earlier import
     * brought in are left out of the plan and counted (R12b-013); a source that holds only those is still found, so the summary
     * can say so and offer to import them again.
     */
    private fun found(jobId: String, sourceName: String, files: List<ScannedFile>, extraSkipped: List<SkippedFile>): ScanResult {
        val planned = MigrationPlanner.plan(files, ZoneId.systemDefault(), labels)
        val plan = planned.copy(skipped = planned.skipped + extraSkipped)
        // Nothing to import is a result of its own, whether or not something was skipped: an empty summary has no Start to offer.
        if (plan.items.isEmpty()) {
            store.delete(jobId)
            return ScanResult.Refused(ScanProblem.NOTHING_FOUND)
        }
        val fresh = plan.withoutImported(imported.all())
        if (fresh.alreadyImported == 0) return ScanResult.Found(ScanJob(jobId, sourceName, plan))
        return ScanResult.Found(ScanJob(jobId, sourceName, fresh.plan, alreadyImported = fresh.alreadyImported, everything = plan))
    }

    /**
     * Lists [parentId]'s children, recursing into folders and stopping at [MAX_FILES]. A folder past [MAX_DEPTH] is still
     * listed, but what it holds is named in [tooDeep] as left out, so nothing is dropped without a trace.
     */
    private fun walk(
        resolver: android.content.ContentResolver,
        treeUri: Uri,
        parentId: String,
        folder: String,
        depth: Int,
        out: MutableList<ScannedFile>,
        tooDeep: MutableList<SkippedFile>,
        beyondDepth: Boolean = false,
    ) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        resolver.query(children, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val documentId = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                if (cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    val child = if (folder.isEmpty()) name else "$folder/$name"
                    if (depth < MAX_HARD_DEPTH) {
                        walk(
                            resolver,
                            treeUri,
                            documentId,
                            child,
                            depth + 1,
                            out,
                            tooDeep,
                            beyondDepth = beyondDepth || depth >= MAX_DEPTH,
                        )
                    } else {
                        // Past the hard limit the folder is not opened at all, and is named as left out.
                        tooDeep += SkippedFile(name = name, folder = folder, reason = SkipReason.TOO_DEEP)
                    }
                    continue
                }
                if (out.size + tooDeep.size >= MAX_FILES) throw TooManyFiles()
                if (beyondDepth) {
                    tooDeep += SkippedFile(name = name, folder = folder, reason = SkipReason.TOO_DEEP)
                    continue
                }
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
                val size = longAt(cursor, 3)
                val modified = longAt(cursor, 4)
                out += ScannedFile(
                    folder = folder,
                    name = name,
                    locator = uri.toString(),
                    sizeBytes = size,
                    modifiedMillis = modified.takeIf { it > 0 } ?: System.currentTimeMillis(),
                    // The provider's document id, not the tree's URI: the same file picked through a parent folder is the same file.
                    fingerprint = ImportedSources.ofDocument(treeUri.authority.orEmpty(), documentId, size, modified),
                    // By name, not by opening the file: a cloud provider would download every file before the person has started
                    // (A11b-025). The importer checks the bytes of each file it copies.
                    format = formatByName(name),
                )
            }
        }
    }

    private fun longAt(cursor: android.database.Cursor, column: Int): Long =
        if (cursor.isNull(column)) 0L else cursor.getLong(column)

    /** The format of the file [open] opens, from its first bytes. Unknown when it cannot be read. */
    private fun sniff(open: () -> InputStream?): ImportFormat = runCatching {
        open()?.use { input -> ImportSniffer.detect(readHead(input, ImportSniffer.HEAD_BYTES)) } ?: ImportFormat.UNKNOWN
    }.getOrDefault(ImportFormat.UNKNOWN)

    private fun displayNameOf(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    private fun problemOf(refused: ZipRefusedException): ScanProblem = when (refused.reason) {
        ZipRefusedException.Reason.TOO_MANY_ENTRIES -> ScanProblem.ZIP_TOO_MANY_ENTRIES
        ZipRefusedException.Reason.TOO_LARGE -> ScanProblem.ZIP_TOO_LARGE
        ZipRefusedException.Reason.ENTRY_TOO_LARGE -> ScanProblem.ZIP_ENTRY_TOO_LARGE
        ZipRefusedException.Reason.RATIO_TOO_HIGH -> ScanProblem.ZIP_RATIO_TOO_HIGH
        ZipRefusedException.Reason.NO_SPACE -> ScanProblem.NO_SPACE
    }

    /** The entries a ZIP is extracted for: the files the importer can read by their name. The bytes decide the rest. */
    private fun wanted(path: String): Boolean =
        path.substringAfterLast('.', "").lowercase() in WANTED_EXTENSIONS

    /** Stops a folder walk that has passed [MAX_FILES]. Private, so it never reaches the caller. */
    private class TooManyFiles : RuntimeException()

    private companion object {
        /** Folders below this depth are still searched, and their files named as left out. */
        const val MAX_DEPTH = 8

        /** The walk never opens a folder deeper than this, so a tree cannot run the stack or the walk for ever. */
        const val MAX_HARD_DEPTH = 64
        const val MAX_FILES = 20_000
        const val DEFAULT_SOURCE = "Scans"
        val WANTED_EXTENSIONS = setOf("pdf", "jpg", "jpeg", "png", "webp")
    }
}

/**
 * The format a file's name says it is, for a folder the walk reads without opening each file (A11b-025). A name is only a guess:
 * the importer checks the bytes of each file it copies and leaves out one that is not what its name says.
 */
internal fun formatByName(name: String): ImportFormat = when (name.substringAfterLast('.', "").lowercase()) {
    "pdf" -> ImportFormat.PDF
    "jpg", "jpeg" -> ImportFormat.JPEG
    "png" -> ImportFormat.PNG
    "webp" -> ImportFormat.WEBP
    else -> ImportFormat.UNKNOWN
}

/**
 * The first [size] bytes of [input], or fewer when it ends sooner. A stream may hand back a few bytes at a time (a provider's pipe
 * does), so the reads go on until the head is full or the stream ends. A single read could stop after one byte, and a PDF's
 * signature at the very start would then read as something else.
 */
internal fun readHead(input: InputStream, size: Int): ByteArray {
    val head = ByteArray(size)
    var filled = 0
    while (filled < size) {
        val read = input.read(head, filled, size - filled)
        if (read < 0) break
        filled += read
    }
    return if (filled == size) head else head.copyOf(filled)
}
