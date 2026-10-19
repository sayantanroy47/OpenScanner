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
import app.openscanner.core.domain.work.WorkerResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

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
        val summary = runCatching {
            engine.resume(runId) {
                // The item is part of the run's progress already; the worker reports how far the batch has got.
                setProgress(workDataOf(KEY_PROGRESS_DONE to it.state.name))
            }
        }.getOrElse {
            OsLog.w(TAG, "recipe run failed: ${it.javaClass.simpleName}")
            return if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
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

        /** Joins the worker registry. Not ready until the engine is, so a wake-up before the app starts is not lost. */
        fun resolver(engine: () -> RecipeEngine?): WorkerResolver = WorkerResolver { context, params ->
            engine()?.let { ready -> RecipeBatchWorker(context, params, ready) }
        }

        /**
         * Queues the run [runId] to be run in the background. One worker per run: an enqueue of a run already queued is kept rather than
         * started twice, so a resumed run is never run by two workers at once.
         */
        fun enqueue(context: Context, runId: String) {
            runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
            val request = OneTimeWorkRequestBuilder<RecipeBatchWorker>()
                .setInputData(workDataOf(KEY_RUN_ID to runId))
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
        scope.launch {
            runCatching { engine.resume(runId, secret) }
                .onFailure { OsLog.w("Recipes", "recipe run stopped: ${it.javaClass.simpleName}") }
        }
    }
}
