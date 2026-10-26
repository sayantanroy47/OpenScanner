// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pack

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.openscanner.core.common.OsLog
import app.openscanner.core.domain.work.WorkKind
import app.openscanner.core.domain.work.WorkTags
import app.openscanner.core.domain.work.WorkerResolver
import app.openscanner.core.security.LanguagePackManager
import app.openscanner.core.security.PackDownloadResult
import kotlinx.coroutines.CancellationException

/**
 * Downloads one language pack in the background (M1 1.9-05).
 *
 * WorkManager rather than a coroutine in the screen because a pack is megabytes: the download has to survive the screen
 * that asked for it, a process death in the middle, and a change of network. What it leaves on disk survives too -
 * [app.openscanner.core.security.PackInstaller] keeps a `.part` file and continues it - so a retry costs only what was not
 * yet downloaded.
 *
 * Only a transient failure is retried, and only [MAX_ATTEMPTS] times; a refusal by the person's consent, or a file that
 * fails its hash, is final, because trying again cannot change either.
 */
class PackDownloadWorker(
    context: Context,
    params: WorkerParameters,
    private val manager: LanguagePackManager,
    private val notifier: PackDownloadNotifier? = null,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val packId = inputData.getString(KEY_PACK_ID) ?: return Result.failure()
        // A foreground download, with its progress in the shade: the person can see it and the system does not stop it when the
        // app leaves the screen. A phone that refuses (no notification permission, a background start) still downloads.
        notifier?.let {
            try {
                setForeground(it.progress(id, packId, null))
            } catch (cancelled: CancellationException) {
                // A cancellation is a stop request, not a refusal: it must reach WorkManager. It is an IllegalStateException too, so it comes first.
                throw cancelled
            } catch (refused: IllegalStateException) {
                OsLog.w("Packs", "foreground notice refused: ${refused::class.simpleName}")
            }
        }
        var shown = -1
        val result = manager.install(packId) { fraction ->
            // Progress is also in the manager's own state, which the screen reads; this is for anything watching the work.
            // The work chip's real number is the percentage, out of 100 (Milestone R, P2). A report is written only when that
            // percentage changes: the progress goes to WorkManager's database, so one per 64 KB block would be a write each time.
            val percent = (fraction * PERCENT).toInt()
            if (percent != shown) {
                shown = percent
                setProgressAsync(workDataOf(KEY_PROGRESS to fraction, *WorkTags.progress(percent, PERCENT)))
                notifier?.let { runCatching { setForegroundAsync(it.progress(id, packId, fraction)) } }
            }
        }
        return when (result) {
            is PackDownloadResult.Installed -> {
                // A new language can read pages that were read as something else: let the backfill look (M1 1.21-03).
                runCatching { app.openscanner.core.domain.ocr.OcrBackfillScheduler(applicationContext).enqueue() }
                Result.success()
            }

            PackDownloadResult.BlockedByConsent -> {
                Result.failure(workDataOf(KEY_REASON to REASON_CONSENT))
            }

            PackDownloadResult.ChecksumMismatch -> {
                Result.failure(workDataOf(KEY_REASON to REASON_CHECKSUM))
            }

            is PackDownloadResult.Failed -> {
                if (runAttemptCount <
                    MAX_ATTEMPTS
                )
                    Result.retry()
                else
                    Result.failure(workDataOf(KEY_REASON to result.reasonKey))
            }
        }
    }

    companion object {
        const val KEY_PACK_ID = "pack_id"
        const val KEY_PROGRESS = "progress"
        const val KEY_REASON = "reason"
        const val REASON_CONSENT = "consent"
        const val REASON_CHECKSUM = "checksum"
        private const val MAX_ATTEMPTS = 3

        fun uniqueName(packId: String) = "openscanner-pack-$packId"

        /** Joins the worker registry beside the other workers. */
        private const val PERCENT = 100

        fun resolver(
            manager: () -> LanguagePackManager?,
            notifier: () -> PackDownloadNotifier? = { null },
        ): WorkerResolver = WorkerResolver { context, params ->
            manager()?.let { ready -> PackDownloadWorker(context, params, ready, notifier()) }
        }
    }
}

/**
 * The notification a pack download shows while it runs (M1 1.9-05). An interface because the notification needs the app's
 * resources (its channel, words and icon), which this module does not have.
 */
fun interface PackDownloadNotifier {
    /** The foreground notice for the download of [packId] at [fraction] (0 to 1), or an indeterminate one for null. */
    fun progress(workId: java.util.UUID, packId: String, fraction: Float?): androidx.work.ForegroundInfo
}

/** Asks for packs to be downloaded, one unique job per pack. */
class PackDownloadScheduler(private val context: Context) {
    /**
     * Queues the download of [packId].
     *
     * @param onMobileData false (the default) waits for an unmetered connection, so a person who has not said otherwise is
     *   never charged for a model; true downloads on any connection.
     */
    fun enqueue(packId: String, onMobileData: Boolean) {
        val manager = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        val constraints = androidx.work.Constraints.Builder()
            .setRequiredNetworkType(if (onMobileData) NetworkType.CONNECTED else NetworkType.UNMETERED)
            .setRequiresStorageNotLow(true)
            .build()
        val request = OneTimeWorkRequestBuilder<PackDownloadWorker>()
            .setConstraints(constraints)
            .setInputData(Data.Builder().putString(PackDownloadWorker.KEY_PACK_ID, packId).build())
            // The work chip's job for a language pack (Milestone R, P2).
            .apply { WorkTags.tags(WorkKind.LANGUAGE_PACK).forEach { addTag(it) } }
            .build()
        // KEEP: asking again for a pack already queued or running must not start a second download of the same files.
        manager.enqueueUniqueWork(PackDownloadWorker.uniqueName(packId), ExistingWorkPolicy.KEEP, request)
    }

    fun cancel(packId: String) {
        runCatching { WorkManager.getInstance(context) }.getOrNull()
            ?.cancelUniqueWork(PackDownloadWorker.uniqueName(packId))
    }
}
