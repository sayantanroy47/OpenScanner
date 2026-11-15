// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.openscanner.core.common.OsLog
import app.openscanner.core.domain.work.WorkKind
import app.openscanner.core.domain.work.WorkTags
import app.openscanner.core.domain.work.WorkerResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Runs a recipe batch in the background (FR-WFL-003, phase 5.5). The run is in the database before the worker starts, so the worker
 * only has to find it by id: [RecipeEngine.resume] runs what is not finished and returns at once for a finished run. A worker the
 * system stops, or the process being killed, is run again and continues from the recorded progress.
 *
 * Progress is reported through WorkManager's progress data after each document, as the number of documents handled and the total.
 */
class RecipeBatchWorker(
    context: Context,
    params: WorkerParameters,
    private val engine: RecipeEngine,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val runId = inputData.getString(KEY_RUN_ID) ?: return Result.failure()
        // A run this process is continuing with its password belongs to that caller. The worker looks again later: if the process ends
        // first, the run is then continued here without the password (see WorkRecipeRunHost.runWithSecret).
        if (engine.isRunningHere(runId)) return Result.retry()
        val summary = try {
            // One read gives the starting count; every document the run then finishes is counted here, so progress does not read the run
            // back after each document.
            val start = engine.progressOf(runId)
            var handled = start?.first ?: 0
            val total = start?.second ?: 0
            engine.resume(runId) { item ->
                // The item is part of the run's progress already; the worker reports how far the batch has got, in its own keys and
                // in the work chip's (R.1's ledger: documents done of the total).
                if (item.state == RecipeItemState.DONE || item.state == RecipeItemState.FAILED) handled++
                setProgress(
                    workDataOf(
                        KEY_PROGRESS_DONE to item.state.name,
                        *WorkTags.progress(done = handled, total = total),
                    ),
                )
            }
        } catch (cancelled: CancellationException) {
            // A stop is not a failure: the run's progress is in the store, and WorkManager runs it again if it should.
            throw cancelled
        } catch (failure: Exception) {
            // A step's own failure is recorded on its document and never reaches here; this is the store or the files failing
            // under the whole run. It is retried a few times, then reported as failed, with what failed in the log.
            val last = runAttemptCount + 1 >= MAX_ATTEMPTS
            OsLog.e(TAG, "recipe run failed, attempt ${runAttemptCount + 1} of $MAX_ATTEMPTS", failure)
            if (!last) return Result.retry()
            // Given up: the run is ended, with the documents it had not finished failed, so it does not read as work in progress for ever.
            runCatching { engine.abandon(runId, RecipeEngine.REASON_STEP_FAILED) }
                .onFailure { OsLog.w(TAG, "recipe run could not be ended (${it.javaClass.simpleName})") }
            return Result.failure()
        }
        return if (summary == null) {
            Result.failure()
        } else {
            Result.success(workDataOf(KEY_SUCCEEDED to summary.succeeded, KEY_FAILED to summary.failed))
        }
    }

    companion object {
        const val KEY_RUN_ID: String = "runId"
        const val KEY_PROGRESS_DONE: String = "lastState"
        const val KEY_SUCCEEDED: String = "succeeded"
        const val KEY_FAILED: String = "failed"
        private const val TAG = "Recipes"
        private const val MAX_ATTEMPTS = 3

        /** How long after a password run starts before the watchdog checks it; see [WorkRecipeRunHost.runWithSecret]. */
        const val PASSWORD_WATCHDOG_MINUTES: Long = 10L

        /** Joins the worker registry. Not ready until the engine is, so a wake-up before the app starts is not lost. */
        fun resolver(engine: () -> RecipeEngine?): WorkerResolver = WorkerResolver { context, params ->
            engine()?.let { ready -> RecipeBatchWorker(context, params, ready) }
        }

        /**
         * Queues the run [runId] to be run in the background. One worker per run: an enqueue of a run already queued is kept rather than
         * started twice, so a resumed run is never run by two workers at once.
         */
        fun enqueue(context: Context, runId: String, delayMinutes: Long = 0) {
            runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
            val request = OneTimeWorkRequestBuilder<RecipeBatchWorker>()
                .setInputData(workDataOf(KEY_RUN_ID to runId))
                .apply { if (delayMinutes > 0) setInitialDelay(delayMinutes, TimeUnit.MINUTES) }
                .apply { WorkTags.tags(WorkKind.RECIPE).forEach { addTag(it) } }
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(uniqueName(runId), ExistingWorkPolicy.KEEP, request)
        }

        fun uniqueName(runId: String): String = "openscanner-recipe-$runId"
    }
}

/**
 * The app's [RecipeRunHost] (phase 5.5): a run is recorded through the engine, a run with no password is queued to [RecipeBatchWorker],
 * and a run with a password is continued in the app's own scope, because the password is never stored for the worker to read.
 */
class WorkRecipeRunHost(
    private val context: Context,
    private val engine: RecipeEngine,
    private val scope: CoroutineScope,
) : RecipeRunHost {
    override suspend fun create(runId: String, recipe: PdfRecipe, documents: List<RecipeDocument>) {
        engine.create(runId, recipe, documents)
    }

    override fun queue(runId: String) {
        RecipeBatchWorker.enqueue(context, runId)
    }

    override fun runWithSecret(runId: String, secret: String) {
        // A watchdog: when the process ends before the run does, the worker continues the run later with no password. Its protect
        // step then fails with the reason saying so, and the run ends, rather than staying in progress for ever. The delay keeps the
        // worker from racing this run for the lock; while the run is still here the worker waits (see doWork).
        RecipeBatchWorker.enqueue(context, runId, delayMinutes = RecipeBatchWorker.PASSWORD_WATCHDOG_MINUTES)
        scope.launch {
            runCatching { engine.resume(runId, secret) }
                .onFailure { OsLog.w("Recipes", "recipe run stopped: ${it.javaClass.simpleName}") }
        }
    }
}
