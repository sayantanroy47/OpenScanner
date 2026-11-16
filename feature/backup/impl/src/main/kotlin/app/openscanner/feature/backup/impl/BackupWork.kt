// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.openscanner.core.common.OsLog
import app.openscanner.core.domain.work.WorkKind
import app.openscanner.core.domain.work.WorkTags
import app.openscanner.core.domain.work.WorkerResolver
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Keeps WorkManager's periodic backup in step with the settings (FR-SND-013).
 *
 * One unique periodic work, [BackupWorker.UNIQUE_NAME], updated in place whenever the schedule or the target changes and
 * cancelled when scheduling is off. WorkManager keeps it across reboots.
 */
@SingleIn(AppScope::class)
@Inject
class BackupScheduler(private val context: Context) {
    fun apply(settings: BackupSettings) {
        val work = WorkManager.getInstance(context)
        val schedule = settings.scheduleValue
        val hasTarget = settings.destinationId != null || settings.folderUri != null
        if (schedule == BackupSchedule.OFF || !hasTarget) {
            work.cancelUniqueWork(BackupWorker.UNIQUE_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<BackupWorker>(schedule.days, TimeUnit.DAYS)
            .setConstraints(BackupConstraints.of(cloud = settings.destinationId != null))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MINUTES, TimeUnit.MINUTES)
            // Periodic: the work chip shows it only while it runs (Milestone R, P2).
            .apply { WorkTags.tags(WorkKind.BACKUP, periodic = true).forEach { addTag(it) } }
            .build()
        work.enqueueUniquePeriodicWork(BackupWorker.UNIQUE_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    private companion object {
        const val BACKOFF_MINUTES = 15L
    }
}

/**
 * What a scheduled backup waits for, as a pure rule so it is tested without WorkManager.
 *
 * A cloud destination waits for Wi-Fi (an unmetered network) and a charger: a backup is the whole library, and the person did
 * not ask for it to be sent over mobile data or on battery. A folder on the phone waits only for enough battery. Both wait for
 * storage that is not low, because the backup is built on it.
 */
object BackupConstraints {
    fun of(cloud: Boolean): Constraints = Constraints.Builder()
        .setRequiredNetworkType(if (cloud) NetworkType.UNMETERED else NetworkType.NOT_REQUIRED)
        .setRequiresCharging(cloud)
        .setRequiresBatteryNotLow(!cloud)
        .setRequiresStorageNotLow(true)
        .build()
}

/**
 * Runs one scheduled backup (FR-SND-013).
 *
 * It is a foreground job while it runs, so the person sees it and the system does not stop a long backup. A failure posts one
 * notification that says why; an unexpected exception becomes a retry, under the backoff, rather than a silent stop.
 */
class BackupWorker(
    context: Context,
    params: WorkerParameters,
    private val backup: ScheduledBackup,
    private val notifications: BackupNotifications,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        // Without the foreground (Android 12 refuses it to work started in the background), the run is ordinary work under
        // WorkManager's time limit. It still runs, and a stop now ends the write at once rather than after the whole library;
        // the log says why a long backup kept stopping.
        try {
            setForeground(notifications.progress(null))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (refused: Exception) {
            OsLog.w(TAG, "scheduled backup runs without a foreground service: ${refused.javaClass.simpleName}")
        }
        var shown = -1
        val run = backup.run(runAttemptCount) { done, total ->
            val percent = if (total > 0) (done * PERCENT / total).toInt().coerceIn(0, PERCENT) else null
            if (percent != null && percent != shown) {
                shown = percent
                runCatching { setForegroundAsync(notifications.progress(percent)) }
                // The work chip's percentage, out of 100 (Milestone R, P2).
                runCatching { setProgressAsync(workDataOf(*WorkTags.progress(percent, PERCENT))) }
            }
        }
        when (run) {
            BackupRun.Done, BackupRun.Skipped -> {
                Result.success()
            }

            BackupRun.Retry -> {
                Result.retry()
            }

            is BackupRun.Failed -> {
                notifications.failed(run.reason)
                // A periodic work's failure and success both wait for the next period; success keeps the work's history clean.
                Result.success()
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Result.retry()
    }

    companion object {
        const val UNIQUE_NAME = "library-backup"
        private const val TAG = "BackupWorker"
        private const val PERCENT = 100

        /** Builds the worker from the app's graph; null while the graph is not ready, which WorkManager treats as "try later". */
        fun resolver(backup: () -> ScheduledBackup?): WorkerResolver = WorkerResolver { context, params ->
            backup()?.let { BackupWorker(context, params, it, BackupNotifications(context)) }
        }
    }
}
