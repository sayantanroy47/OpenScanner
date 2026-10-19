// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.work.WorkerResolver
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Runs an import in the background (M1 1.12-06).
 *
 * WorkManager rather than a coroutine in the screen, because fifty photographs or a two-hundred-page PDF take as long as they
 * take, and must not stop when the person leaves the screen or the process is trimmed. The library stays interactive: pages
 * arrive one at a time and the document appears in the list as soon as its first page is in.
 *
 * The files were copied into the app before this was queued ([ImportStager]), so the work does not depend on a permission a
 * picker or a share intent granted for as long as its own screen lived.
 */
class ImportWorker(
    context: Context,
    params: WorkerParameters,
    private val job: ImportJob,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val paths = inputData.getStringArray(KEY_PATHS) ?: return Result.failure()
        val names = inputData.getStringArray(KEY_NAMES) ?: paths.map { File(it).name }.toTypedArray()
        val request = ImportRequest(
            files = paths.mapIndexed { index, path ->
                StagedFile(File(path), names.getOrElse(index) { File(path).name })
            },
            target = inputData.getString(KEY_TARGET)?.let(::DocumentId),
            title = inputData.getString(KEY_TITLE),
            pdfs = PdfImportMode.fromName(inputData.getString(KEY_PDFS)),
        )
        val outcome = job.run(request) { done, total ->
            setProgressAsync(workDataOf(KEY_DONE to done, KEY_TOTAL to total))
        }
        val output = workDataOf(
            KEY_DOCUMENTS to outcome.documents.map { it.value }.toTypedArray(),
            KEY_PAGES to outcome.pagesImported,
            KEY_FAILED to outcome.failed.toTypedArray(),
        )
        // A run that imported nothing is a failure the person is told about; a partial one is a success that lists
        // what was left out. Nothing is retried: the staged files are gone, and the same files would fail the same way.
        return if (outcome.isTotalFailure) Result.failure(output) else Result.success(output)
    }

    companion object {
        const val KEY_PATHS = "paths"
        const val KEY_NAMES = "names"
        const val KEY_TARGET = "target"
        const val KEY_TITLE = "title"
        const val KEY_PDFS = "pdfs"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_DOCUMENTS = "documents"
        const val KEY_PAGES = "pages"
        const val KEY_FAILED = "failed"

        fun resolver(job: () -> ImportJob?): WorkerResolver = WorkerResolver { context, params ->
            job()?.let { ready -> ImportWorker(context, params, ready) }
        }
    }
}

/** What an import is doing, for the screen that watches it. */
sealed interface ImportProgress {
    data object Queued : ImportProgress

    data class Running(val done: Int, val total: Int) : ImportProgress

    data class Finished(val outcome: ImportOutcome) : ImportProgress

    /** The work was cancelled or could not run at all. */
    data object Lost : ImportProgress
}

/** Queues imports and reports how they go. */
class ImportScheduler(private val context: Context) {
    /** Queues [request] and returns the id to watch it by, or null when background work is unavailable. */
    fun enqueue(request: ImportRequest): UUID? {
        val manager = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return null
        val data = Data.Builder()
            .putStringArray(ImportWorker.KEY_PATHS, request.files.map { it.file.absolutePath }.toTypedArray())
            .putStringArray(ImportWorker.KEY_NAMES, request.files.map { it.displayName }.toTypedArray())
            .also { builder ->
                request.target?.let { builder.putString(ImportWorker.KEY_TARGET, it.value) }
                request.title?.let { builder.putString(ImportWorker.KEY_TITLE, it) }
                builder.putString(ImportWorker.KEY_PDFS, request.pdfs.name)
            }
            .build()
        val work = OneTimeWorkRequestBuilder<ImportWorker>().setInputData(data).build()
        manager.enqueue(work)
        return work.id
    }

    /** The state of the import with [id], as it changes. */
    fun watch(id: UUID): Flow<ImportProgress> =
        WorkManager.getInstance(context).getWorkInfoByIdFlow(id).map { it?.toProgress() ?: ImportProgress.Lost }

    private fun WorkInfo.toProgress(): ImportProgress = when (state) {
        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> ImportProgress.Queued

        WorkInfo.State.RUNNING -> ImportProgress.Running(
            progress.getInt(ImportWorker.KEY_DONE, 0),
            progress.getInt(ImportWorker.KEY_TOTAL, 0),
        )

        WorkInfo.State.SUCCEEDED, WorkInfo.State.FAILED -> ImportProgress.Finished(
            ImportOutcome(
                documents = outputData.getStringArray(ImportWorker.KEY_DOCUMENTS).orEmpty().map(::DocumentId),
                pagesImported = outputData.getInt(ImportWorker.KEY_PAGES, 0),
                failed = outputData.getStringArray(ImportWorker.KEY_FAILED).orEmpty().toList(),
            ),
        )

        WorkInfo.State.CANCELLED -> ImportProgress.Lost
    }
}

/**
 * Copies chosen files into the app (M1 1.12-02, 1.12-05).
 *
 * A URI from a picker or a share intent is a grant that lasts for a screen, not for a worker, so each file is copied
 * the moment it is chosen: into its own folder, under the name the sender gave it. Only after that is the work queued.
 */
class ImportStager(
    private val resolver: ContentResolver,
    private val root: File,
    private val dispatchers: AppDispatchers,
    private val clock: () -> Long = System::nanoTime,
) {
    /** Copies [uris]; one that cannot be read is left out, and the rest are returned in order. */
    suspend fun stage(uris: List<Uri>): List<StagedFile> = withContext(dispatchers.io) {
        val batch = File(root, clock().toString()).apply { mkdirs() }
        uris.mapIndexedNotNull { index, uri ->
            runCatching {
                val name = displayNameOf(uri) ?: "file-$index"
                val target = File(batch, "${index.toString().padStart(3, '0')}-${safe(name)}")
                resolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
                    ?: error("no stream for $uri")
                StagedFile(target, name)
            }.getOrNull()
        }
    }

    private fun displayNameOf(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment

    /** A name that is safe as a file name on every filesystem the app writes to. */
    private fun safe(name: String): String = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(MAX_NAME)

    private companion object {
        const val MAX_NAME = 80
    }
}
