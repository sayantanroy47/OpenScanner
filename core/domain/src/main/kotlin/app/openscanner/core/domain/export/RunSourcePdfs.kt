// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsLog
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The PDF a recipe or automation run reads for one document (X7-011, A14-008).
 *
 * A PDF document is read from its own file. A scan has no PDF file, so it is exported as a PDF, the way Share makes one, and a copy
 * is kept for the run in its own folder: the run is queued and read later by the background worker, so the file has to outlive the
 * call that asked for it, and the export cache it came from may be cleared at any time. The copy is the run's alone, removed by
 * [release] when the run no longer needs it, and by [sweep] at app start for a run that never said so.
 */
class RunSourcePdfs(
    private val documents: DocumentRepository,
    private val export: ExportDocument,
    /** The folder the scans' copies are kept in, under the app's cache. */
    private val folder: File,
    private val dispatchers: AppDispatchers,
) {
    /** True when [documentId] can be given to a run: a live PDF document with its file, or a live scan with pages. */
    suspend fun canProvide(documentId: DocumentId): Boolean {
        val document = documents.document(documentId)?.takeUnless { it.isTrashed } ?: return false
        return if (document.kind == DocumentKind.PDF) documents.pdfFile(documentId) != null else document.pageCount > 0
    }

    /**
     * The file run [runId] reads for [documentId], or null when there is none (the document is gone or in Trash, or the scan could
     * not be exported). For a scan it is a copy only this run holds.
     */
    suspend fun sourceFor(documentId: DocumentId, runId: String): File? {
        val document = documents.document(documentId)?.takeUnless { it.isTrashed } ?: return null
        if (document.kind == DocumentKind.PDF) return documents.pdfFile(documentId)
        if (document.pageCount <= 0) return null
        val artifact = export.export(document, ExportSpec(format = ExportFormat.PDF)).getOrNull() ?: return null
        return withContext(dispatchers.io) {
            val target = fileOf(runId, documentId)
            try {
                target.parentFile?.mkdirs()
                val staged = File(target.parentFile, "${target.name}.tmp")
                Files.copy(File(artifact.path).toPath(), staged.toPath(), StandardCopyOption.REPLACE_EXISTING)
                Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                target
            } catch (failure: IOException) {
                OsLog.w(TAG, "a scan's PDF for a run could not be kept: ${failure.javaClass.simpleName}")
                target.delete()
                null
            }
        }
    }

    /** Removes the copies made for run [runId]; a PDF document's own file is never touched. */
    suspend fun release(runId: String) {
        withContext(dispatchers.io) {
            val prefix = "${safe(runId)}$SEPARATOR"
            folder.listFiles()?.filter { it.name.startsWith(prefix) }?.forEach { it.delete() }
        }
    }

    /**
     * Removes copies older than [maxAgeMillis]: a run that was queued, ran and ended without [release]. A week, because a queued run
     * may wait for its conditions for a while, and a copy deleted under a run that has not started would fail it. Returns how many
     * went.
     */
    suspend fun sweep(maxAgeMillis: Long = STALE_AFTER_MILLIS, now: Long = System.currentTimeMillis()): Int =
        withContext(dispatchers.io) {
            folder.listFiles()?.filter { it.isFile && now - it.lastModified() > maxAgeMillis }?.count { it.delete() } ?: 0
        }

    private fun fileOf(runId: String, documentId: DocumentId): File =
        File(folder, "${safe(runId)}$SEPARATOR${safe(documentId.value)}.pdf")

    private fun safe(text: String): String = text.replace(UNSAFE, "_")

    private companion object {
        const val TAG = "RunSourcePdfs"
        const val SEPARATOR = "__"
        const val STALE_AFTER_MILLIS = 7L * 24 * 60 * 60 * 1000
        val UNSAFE = Regex("[^A-Za-z0-9.-]")
    }
}
