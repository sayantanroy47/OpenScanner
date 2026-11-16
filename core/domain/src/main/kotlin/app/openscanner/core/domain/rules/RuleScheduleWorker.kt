// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.openscanner.core.common.OsLog
import app.openscanner.core.domain.work.WorkKind
import app.openscanner.core.domain.work.WorkTags
import app.openscanner.core.domain.work.WorkerResolver
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Runs the scheduled automations once a day (FR-WFL-002: scheduled triggers, such as a monthly report; R.7: read from the
 * one automation table).
 *
 * A daily periodic job is the finest grain WorkManager's periodic work offers at a useful cost, and [RuleEngine.runScheduled]
 * decides which rules are due, so a monthly rule runs on the first day its period has passed and not every day.
 */
class RuleScheduleWorker(
    context: Context,
    params: WorkerParameters,
    private val engine: RuleEngine,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // A cancelled worker (the system stopped it) is rethrown, not counted as a failed run: runCatching would swallow it (A11e).
        val ran = try {
            engine.runScheduled()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            OsLog.w(TAG, "scheduled rules failed: ${failure.javaClass.simpleName}")
            false
        }
        return if (ran)
            Result.success()
        else if (runAttemptCount < MAX_ATTEMPTS)
            Result.retry()
        else
            Result.failure()
    }

    companion object {
        const val UNIQUE_PERIODIC_NAME: String = "openscanner-rules-schedule"
        private const val TAG = "Rules"
        private const val MAX_ATTEMPTS = 3

        /** Joins the worker registry, as the other workers do. Not ready until the engine is, so a wake-up before then is not lost. */
        fun resolver(engine: () -> RuleEngine?): WorkerResolver = WorkerResolver { context, params ->
            engine()?.let { ready -> RuleScheduleWorker(context, params, ready) }
        }

        /** Enqueues the daily job once. An existing job is kept, so calling this at every start does not reset its timing. */
        fun schedulePeriodic(context: Context) {
            runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
            // Tagged for the work chip (R.1's ledger): a periodic job shows there only while it runs or after it failed.
            val request = PeriodicWorkRequestBuilder<RuleScheduleWorker>(1, TimeUnit.DAYS)
                .apply { WorkTags.tags(WorkKind.RULES, periodic = true).forEach { addTag(it) } }
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
