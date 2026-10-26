// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pipeline

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.openscanner.core.common.OsLog
import app.openscanner.core.domain.work.WorkKind
import app.openscanner.core.domain.work.WorkTags
import app.openscanner.core.domain.work.WorkerResolver
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.CancellationException

/**
 * Something that can ask for a document to be processed; what `DocumentActions` and the review screen call when a
 * recipe changed. An interface so those callers do not know WorkManager exists, and so a test can record requests.
 */
fun interface ProcessingRequester {
    fun request(documentId: DocumentId)

    companion object {
        /** Requests nothing; for tests and for a build with no background work. */
        val None = ProcessingRequester { }
    }
}

/**
 * Runs the document pipeline in the background (D5).
 *
 * WorkManager rather than a coroutine in the ViewModel because the work has to survive the screen that asked for it,
 * and the process that was running it: a 20-page document that is being rendered when the user locks the phone is
 * finished after they unlock it, from the same unique work, without a second run racing the first.
 */
class PipelineWorker(
    context: Context,
    params: WorkerParameters,
    private val pipeline: DocumentPipeline,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_DOCUMENT_ID) ?: return Result.failure()
        val result = try {
            pipeline.process(DocumentId(id))
        } catch (cancelled: CancellationException) {
            // WorkManager stopping the run is not a failure to retry: the cancellation reaches it.
            throw cancelled
        } catch (error: Exception) {
            OsLog.e("Pipeline", "worker run threw; attempt $runAttemptCount", error)
            null
        }
        if (result != null && result.isSuccess) return Result.success()
        // Transient failures (a locked database, a file the OS has not released) are worth another go; a
        // persistent one must not become an endless retry loop that drains the battery.
        return if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    companion object {
        const val KEY_DOCUMENT_ID = "document_id"
        private const val MAX_ATTEMPTS = 3

        fun uniqueName(documentId: DocumentId) = "openscanner-pipeline-${documentId.value}"

        /** Joins the worker registry beside the worker, as `TrashPurgeWorker` does. */
        fun resolver(pipeline: () -> DocumentPipeline?): WorkerResolver = WorkerResolver { context, params ->
            pipeline()?.let { ready -> PipelineWorker(context, params, ready) }
        }
    }
}

/**
 * Enqueues pipeline work, one unique job per document.
 *
 * `APPEND_OR_REPLACE`: a request that arrives while the same document is being processed must run **after** the
 * current run, because the recipe may have changed under it. `REPLACE` would cancel a half-written render and
 * `KEEP` would drop the new request, leaving a stale thumbnail until the next edit.
 */
class PipelineScheduler(private val context: Context) : ProcessingRequester {
    override fun request(documentId: DocumentId) {
        runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        val request = OneTimeWorkRequestBuilder<PipelineWorker>()
            .setInputData(Data.Builder().putString(PipelineWorker.KEY_DOCUMENT_ID, documentId.value).build())
            // The work chip's job for preparing pages, about this document (Milestone R, P2).
            .apply { WorkTags.tags(WorkKind.PREPARING_PAGES, documentId.value).forEach { addTag(it) } }
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            PipelineWorker.uniqueName(documentId),
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request,
        )
    }
}
