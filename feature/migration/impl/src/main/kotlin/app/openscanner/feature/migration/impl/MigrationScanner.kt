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
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.time.ZoneId
import java.util.UUID

/** A scan that found something to import: the job it belongs to, the name of the folder or ZIP, and what it holds. */
data class ScanJob(
    val jobId: String,
    val sourceName: String,
    val plan: MigrationPlan,
)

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
        try {
            walk(resolver, treeUri, rootId, folder = "", depth = 0, out = files)
        } catch (tooMany: TooManyFiles) {
            return@withContext ScanResult.Refused(ScanProblem.TOO_MANY_FILES)
        }
        found(jobId, sourceName, files, extraSkipped = emptyList())
    }

    /** Scans the ZIP [zipUri]: its entries are extracted into the job's folder under [ZipLimits], then looked through like a folder. */
    suspend fun scanZip(zipUri: Uri): ScanResult = withContext(dispatchers.io) {
        val resolver = context.contentResolver
        val jobId = UUID.randomUUID().toString()
        store.sweep(keep = jobId)
        val sourceName = displayNameOf(zipUri)?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: DEFAULT_SOURCE
        val extraction = try {
            val input = resolver.openInputStream(zipUri) ?: return@withContext ScanResult.Refused(ScanProblem.UNREADABLE)
            input.use { ZipExtraction.extract(it, store.sourceDir(jobId), ZipLimits(), accept = ::wanted) }
        } catch (refused: ZipRefusedException) {
            store.delete(jobId)
            return@withContext ScanResult.Refused(problemOf(refused))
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
            )
        }
        val extraSkipped = extraction.skipped.map { skipped ->
            SkippedFile(
                name = skipped.name.substringAfterLast('/'),
                folder = skipped.name.substringBeforeLast('/', missingDelimiterValue = ""),
                reason = if (skipped.reason == ZipSkipReason.UNSAFE_PATH) SkipReason.UNSAFE_PATH else SkipReason.UNSUPPORTED_FORMAT,
            )
        }
        found(jobId, sourceName, files, extraSkipped)
    }

    /** Builds the plan from what was found, and deletes the job's files when there is nothing to import. */
    private fun found(jobId: String, sourceName: String, files: List<ScannedFile>, extraSkipped: List<SkippedFile>): ScanResult {
        val planned = MigrationPlanner.plan(files, sourceName, ZoneId.systemDefault(), labels)
        val plan = planned.copy(skipped = planned.skipped + extraSkipped)
        // Nothing to import is a result of its own, whether or not something was skipped: an empty summary has no Start to offer.
        if (plan.items.isEmpty()) {
            store.delete(jobId)
            return ScanResult.Refused(ScanProblem.NOTHING_FOUND)
        }
        return ScanResult.Found(ScanJob(jobId, sourceName, plan))
    }

    /** Lists [parentId]'s children, recursing into folders up to [MAX_DEPTH] and stopping at [MAX_FILES]. */
    private fun walk(
        resolver: android.content.ContentResolver,
        treeUri: Uri,
        parentId: String,
        folder: String,
        depth: Int,
        out: MutableList<ScannedFile>,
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
                    if (depth < MAX_DEPTH) {
                        val child = if (folder.isEmpty()) name else "$folder/$name"
                        walk(resolver, treeUri, documentId, child, depth + 1, out)
                    }
                    continue
                }
                if (out.size >= MAX_FILES) throw TooManyFiles()
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
                out += ScannedFile(
                    folder = folder,
                    name = name,
                    locator = uri.toString(),
                    sizeBytes = longAt(cursor, 3),
                    modifiedMillis = longAt(cursor, 4).takeIf { it > 0 } ?: System.currentTimeMillis(),
                    format = sniff { resolver.openInputStream(uri) },
                )
            }
        }
    }

    private fun longAt(cursor: android.database.Cursor, column: Int): Long =
        if (cursor.isNull(column)) 0L else cursor.getLong(column)

    /** The format of the file [open] opens, from its first bytes. Unknown when it cannot be read. */
    private fun sniff(open: () -> InputStream?): ImportFormat = runCatching {
        open()?.use { input ->
            val head = ByteArray(ImportSniffer.HEAD_BYTES)
            val read = input.read(head)
            ImportSniffer.detect(if (read < head.size) head.copyOf(maxOf(read, 0)) else head)
        } ?: ImportFormat.UNKNOWN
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
    }

    /** The entries a ZIP is extracted for: the files the importer can read by their name. The bytes decide the rest. */
    private fun wanted(path: String): Boolean =
        path.substringAfterLast('.', "").lowercase() in WANTED_EXTENSIONS

    /** Stops a folder walk that has passed [MAX_FILES]. Private, so it never reaches the caller. */
    private class TooManyFiles : RuntimeException()

    private companion object {
        const val MAX_DEPTH = 8
        const val MAX_FILES = 20_000
        const val DEFAULT_SOURCE = "Scans"
        val WANTED_EXTENSIONS = setOf("pdf", "jpg", "jpeg", "png", "webp")
    }
}
