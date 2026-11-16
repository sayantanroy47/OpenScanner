// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.openscanner.core.common.OsLog
import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.domain.work.WorkerResolver
import app.openscanner.feature.sendto.api.DestinationIds
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Starts sends as WorkManager work (FR-SND-007).
 *
 * One unique work per job, named by the job's id, so a job has at most one worker. The constraints come from the person's
 * settings: a cloud destination waits for an unmetered connection when Wi-Fi only is on, and for charging when that is on. A folder
 * on the phone needs neither, so it is sent at once. Failures back off exponentially from 30 seconds; WorkManager keeps the work
 * across process death and a reboot.
 */
@ContributesBinding(AppScope::class, binding = binding<UploadScheduler>())
@SingleIn(AppScope::class)
@Inject
class WorkUploadScheduler(
    private val context: Context,
    private val settings: TypedSettingsStore<SendToSettings>,
    private val profiles: ProfileStore,
) : UploadScheduler {
    override suspend fun schedule(job: UploadJob, replace: Boolean) {
        // A profile's constraints are its destination's: a profile that sends to the folder waits for nothing, as the folder does.
        val destination = profiles.destinationOf(job.destinationId)
        val request: OneTimeWorkRequest = OneTimeWorkRequestBuilder<UploadWorker>()
            .setInputData(workDataOf(UploadWorker.KEY_JOB_ID to job.id))
            .setConstraints(UploadConstraints.forDestination(destination, settings.get()))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UploadWorker.uniqueName(job.id),
            if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            request,
        )
    }

    override fun cancel(id: Long) {
        WorkManager.getInstance(context).cancelUniqueWork(UploadWorker.uniqueName(id))
    }

    /**
     * The next attempt for a destination that named a wait, under the send's own constraints and after the wait. The unique name
     * makes it replace the attempt that asked, which ends as soon as this is queued.
     */
    override suspend fun scheduleAfter(job: UploadJob, delayMillis: Long) {
        val destination = profiles.destinationOf(job.destinationId)
        val request: OneTimeWorkRequest = OneTimeWorkRequestBuilder<UploadWorker>()
            .setInputData(workDataOf(UploadWorker.KEY_JOB_ID to job.id))
            .setConstraints(UploadConstraints.forDestination(destination, settings.get()))
            .setInitialDelay(delayMillis.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(UploadWorker.uniqueName(job.id), ExistingWorkPolicy.REPLACE, request)
    }

    /** "Send now": the same worker, without the Wi-Fi or charging constraints the settings ask for (Milestone R, R.9). */
    override suspend fun scheduleNow(job: UploadJob) {
        val request: OneTimeWorkRequest = OneTimeWorkRequestBuilder<UploadWorker>()
            .setInputData(workDataOf(UploadWorker.KEY_JOB_ID to job.id))
            .setConstraints(Constraints.NONE)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(UploadWorker.uniqueName(job.id), ExistingWorkPolicy.REPLACE, request)
    }

    private companion object {
        const val BACKOFF_SECONDS = 30L
    }
}

/**
 * The constraints a send waits for (FR-SND-007), as a pure rule so it can be tested without WorkManager.
 *
 * A folder on the phone needs no network and no charger. A cloud destination needs a connection: an unmetered one when Wi-Fi only
 * is on, any connection otherwise, and a charger when charging-only is on.
 */
object UploadConstraints {
    fun forDestination(destinationId: String, settings: SendToSettings): Constraints {
        val needsNetwork = destinationId != DestinationIds.FOLDER
        return Constraints.Builder()
            .setRequiredNetworkType(
                when {
                    !needsNetwork -> NetworkType.NOT_REQUIRED
                    settings.wifiOnly -> NetworkType.UNMETERED
                    else -> NetworkType.CONNECTED
                },
            )
            .setRequiresCharging(needsNetwork && settings.chargingOnly)
            .build()
    }

    /**
     * True when a send to [destinationId] is held for Wi-Fi or for charging under [settings], so it can sit in Sending for a while
     * (Milestone R, R.fix1: the share sheet's snackbar says so). A folder on the phone is never held.
     */
    fun waits(destinationId: String, settings: SendToSettings): Boolean =
        destinationId != DestinationIds.FOLDER && (settings.wifiOnly || settings.chargingOnly)
}

/**
 * Runs one send attempt (FR-SND-007, NFR-REL-003).
 *
 * The worker holds no state of its own: everything it needs is on the job's row, so a worker that is killed and started again
 * picks up where the row says. Any unexpected exception becomes a retry, not a silent failure: the row stays visible and the
 * backoff applies.
 */
class UploadWorker(
    context: Context,
    params: WorkerParameters,
    private val sendQueue: SendQueue,
    private val notifications: UploadNotifications,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val jobId = inputData.getLong(KEY_JOB_ID, NO_JOB)
        if (jobId == NO_JOB) return Result.failure()
        return try {
            // The send is a foreground job while the file goes, so the person sees its progress and the system does not stop it.
            sendQueue.jobFor(jobId)?.let { job -> noticeFor(job)?.let { showProgress(it) } }
            var shown = -1
            val step = sendQueue.run(jobId) { job ->
                val percent = UploadNotice.percentOf(job)
                if (percent != null && percent != shown) {
                    shown = percent
                    noticeFor(job)?.let { showProgressInBackground(it) }
                }
            }
            // The outcome is announced once the row says what happened, so the notice never disagrees with the Sending list.
            sendQueue.jobFor(jobId)?.let { job -> notifications.post(jobId, noticeFor(job)) }
            when (step) {
                SendStep.DONE -> Result.success()
                SendStep.RETRY -> Result.retry()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            OsLog.i("Send", "attempt for job $jobId raised ${failure::class.simpleName}")
            // The row is settled here, so it does not stay Running while no worker is: failed once its attempts are used up, otherwise
            // waiting for the retry. The outcome is announced as for any other attempt.
            val step = sendQueue.attemptCrashed(jobId)
            sendQueue.jobFor(jobId)?.let { job -> notifications.post(jobId, noticeFor(job)) }
            when (step) {
                SendStep.DONE -> Result.failure()
                SendStep.RETRY -> Result.retry()
            }
        }
    }

    private suspend fun noticeFor(job: UploadJob): UploadNotice? =
        UploadNotice.forJob(job, sendQueue.labelFor(job.destinationId, applicationContext))

    /** Shows a send in progress as this worker's foreground notice. The system may refuse a background start; the send goes on. */
    private suspend fun showProgress(notice: UploadNotice) {
        val sending = notice as? UploadNotice.Sending ?: return
        // A refused start is not an error: the send goes on without the notice. A cancellation is not swallowed, so the worker stops.
        try {
            setForeground(notifications.progress(sending))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (refused: Exception) {
            OsLog.i("Send", "foreground notice refused: ${refused::class.simpleName}")
        }
    }

    private fun showProgressInBackground(notice: UploadNotice) {
        val sending = notice as? UploadNotice.Sending ?: return
        try {
            setForegroundAsync(notifications.progress(sending))
        } catch (refused: Exception) {
            OsLog.i("Send", "foreground notice refused: ${refused::class.simpleName}")
        }
    }

    companion object {
        const val KEY_JOB_ID = "jobId"
        private const val NO_JOB = -1L

        /** The unique-work name for [jobId]. The name is what keeps one worker per job. */
        fun uniqueName(jobId: Long): String = "upload-job-$jobId"

        /** Builds the worker from the app's graph; null while the graph is not ready, which WorkManager treats as "try later". */
        fun resolver(queue: () -> SendQueue?): WorkerResolver = WorkerResolver { context, params ->
            queue()?.let { UploadWorker(context, params, it, UploadNotifications(context)) }
        }
    }
}
