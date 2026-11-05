// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pipeline

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.openscanner.core.common.OsLog
import app.openscanner.core.domain.work.WorkerResolver
import kotlinx.coroutines.CancellationException

/**
 * Draws again, in the background, the pages an earlier build drew ([DocumentPipeline.refreshRenders], D6).
 *
 * An update that changes how pages are drawn (the engine versions in their render keys) left every existing page and library card
 * showing the old drawing, because the screens show the render a page records and only an edit or an export drew it afresh: a red
 * cover the new build keeps red still looked pink in the library and the viewer. Enqueued at each start as one unique job that is
 * kept if it is already waiting; a run with nothing stale reads the pages' keys and stops, and it waits for a battery that is not low.
 */
class RenderRefreshWorker(
    context: Context,
    params: WorkerParameters,
    private val pipeline: DocumentPipeline,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        pipeline.refreshRenders()
        Result.success()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        // A locked database or a file the OS has not released is worth another go; a persistent failure must not loop.
        OsLog.e("Pipeline", "render refresh threw; attempt $runAttemptCount", error)
        if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    companion object {
        private const val MAX_ATTEMPTS = 3
        const val UNIQUE_NAME = "openscanner-render-refresh"

        /** Joins the worker registry beside the worker, as `PipelineWorker` does. */
        fun resolver(pipeline: () -> DocumentPipeline?): WorkerResolver = WorkerResolver { context, params ->
            pipeline()?.let { ready -> RenderRefreshWorker(context, params, ready) }
        }

        /** Asks for one sweep. A sweep already waiting is kept, so a quick restart does not queue a second one. */
        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<RenderRefreshWorker>()
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
