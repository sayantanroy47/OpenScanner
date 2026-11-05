// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.versions

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.openscanner.core.data.versions.DocumentVersions
import app.openscanner.core.data.versions.RetentionPolicy
import app.openscanner.core.domain.work.WorkerResolver
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Applies the person's "Keep versions" choice to every document once a day (FR-LIB-012, phase 5.5).
 *
 * A snapshot applies the retention policy as it is made, so this sweep only catches what the policy would now remove without a new
 * snapshot: a version that has aged past the limit, or the count after the person lowers the number to keep. It runs when the phone
 * is idle and the battery is not low, because it deletes files and a background job should not compete with the person's own work.
 */
class VersionSweepWorker(
    context: Context,
    params: WorkerParameters,
    private val versions: DocumentVersions,
    private val retention: suspend () -> RetentionPolicy,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        versions.sweep(retention())
        Result.success()
    } catch (cancelled: CancellationException) {
        // A cancelled job is stopped by WorkManager, not retried.
        throw cancelled
    } catch (failure: Exception) {
        // A failure that might be transient, such as a locked database, is retried a few times; one that persists must not become an
        // endless retry that drains the battery.
        if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    companion object {
        /** The unique name of the daily job; a later start keeps the scheduled one rather than resetting its timing. */
        const val UNIQUE_PERIODIC_NAME: String = "openscanner-version-sweep"
        private const val MAX_ATTEMPTS = 3

        /**
         * Joins the worker registry beside the worker. [versions] returns null until the document store is ready, and null means
         * "cannot build yet", so a wake-up before the app has started is not lost. [retention] reads the person's choice when the sweep
         * runs, so a change in Settings applies to the next sweep without rescheduling.
         */
        fun resolver(versions: () -> DocumentVersions?, retention: suspend () -> RetentionPolicy): WorkerResolver =
            WorkerResolver { context, params ->
                versions()?.let { VersionSweepWorker(context, params, it, retention) }
            }

        /**
         * The daily request: once a day, and only while the battery is not low. It does not wait for the phone to be idle: many phones
         * are never idle for long, so the sweep then rarely ran and old versions outlived the Keep versions setting (A6-016).
         */
        fun periodicRequest(): PeriodicWorkRequest = PeriodicWorkRequestBuilder<VersionSweepWorker>(1, TimeUnit.DAYS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiresBatteryNotLow(true)
                    .build(),
            )
            .build()

        /**
         * Enqueues the daily sweep. Called at every start. UPDATE, not KEEP, so a job scheduled before the idle constraint was dropped
         * takes the new constraints; the run timing is kept either way.
         */
        fun schedulePeriodic(context: Context) {
            runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                periodicRequest(),
            )
        }
    }
}
