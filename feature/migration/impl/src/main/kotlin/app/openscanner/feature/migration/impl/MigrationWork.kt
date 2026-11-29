// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker.Result
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File
import java.util.UUID

/** What a queued migration or export is doing, for the screen that watches it. [T] is what a finished one made. */
sealed interface WorkProgress<out T> {
    /** Waiting for the system to run it. */
    data object Queued : WorkProgress<Nothing>

    /** Running; [done] of [total] files so far. [total] is 0 until the worker has counted them. */
    data class Running(val done: Int, val total: Int) : WorkProgress<Nothing>

    data class Finished<out T>(val outcome: T) : WorkProgress<T>

    /** Stopped without a result. */
    data object Failed : WorkProgress<Nothing>

    /** Stopped because the person asked ([MigrationScheduler.cancelExport]), not because it failed (R12b-014). */
    data object Cancelled : WorkProgress<Nothing>

    /**
     * Stopped on a condition the person can fix (folder access lost, phone storage full). The manifest is kept, so [jobId] can be
     * resumed from where it stopped (A11b-023).
     */
    data class Stopped(val reason: MigrationStoppedException.Reason, val jobId: String) : WorkProgress<Nothing>
}

/**
 * Queues migration imports and library exports as foreground WorkManager work (FR-LIB-018, FR-LIB-019).
 *
 * An import is saved as a manifest before it is queued, so the worker finds its plan on the phone whatever the process did
 * in between; an export needs no record of its own, because it is not resumable.
 */
@SingleIn(AppScope::class)
@Inject
class MigrationScheduler(private val context: Context) {
    private val store = MigrationStore(File(context.filesDir, "migration"))

    @Volatile
    private var startedImport: UUID? = null

    /** The job of [startedImport], so Stop can ask it to end (A11a-011). */
    @Volatile
    private var startedJob: String? = null

    /** Saves [job]'s plan as its manifest and queues the import. Returns the id to watch it by. */
    fun startImport(job: ScanJob, keepInNewFolder: Boolean): UUID {
        store.write(
            MigrationManifest(
                jobId = job.jobId,
                sourceName = job.sourceName,
                startedAtMillis = System.currentTimeMillis(),
                keepInNewFolder = keepInNewFolder,
                plan = job.plan,
            ),
        )
        val request = OneTimeWorkRequestBuilder<MigrationImportWorker>()
            .setInputData(workDataOf(MigrationImportWorker.KEY_JOB to job.jobId))
            // The work chip's job for an import (Milestone R, P2).
            .apply { WorkTags.tags(WorkKind.IMPORT).forEach { addTag(it) } }
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            MigrationImportWorker.uniqueName(job.jobId),
            ExistingWorkPolicy.KEEP,
            request,
        )
        startedImport = request.id
        startedJob = job.jobId
        return request.id
    }

    /**
     * The import this process started and has not been asked to forget, or null. A screen that opens again watches it,
     * so leaving the import screen does not show a second import of the same files as if nothing were running.
     */
    fun lastImport(): UUID? = startedImport

    /** Forgets the import [lastImport] names, when the person starts a new choice of source. */
    fun forgetImport() {
        startedImport = null
        startedJob = null
    }

    /**
     * Asks the import this process started to stop at its next batch (A11a-011). Its manifest and copies are kept, and the work ends
     * as a stop that Resume and Discard can act on. Does nothing when no import is running.
     */
    fun requestStopOfLastImport() {
        startedJob?.let { store.requestStop(it) }
    }

    /**
     * Queues the import [jobId] again from where its manifest says it stopped (A11b-023). Its documents and files stay as they are;
     * nothing is imported twice. Returns the id to watch it by.
     */
    fun resumeImport(jobId: String): UUID {
        // A stop asked for the run that is being resumed must not stop this one before it starts (A11a-011).
        store.clearStopRequest(jobId)
        val request = OneTimeWorkRequestBuilder<MigrationImportWorker>()
            .setInputData(workDataOf(MigrationImportWorker.KEY_JOB to jobId))
            .apply { WorkTags.tags(WorkKind.IMPORT).forEach { addTag(it) } }
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            MigrationImportWorker.uniqueName(jobId),
            ExistingWorkPolicy.REPLACE,
            request,
        )
        startedImport = request.id
        startedJob = jobId
        return request.id
    }

    /**
     * Removes the import [jobId] that stopped: its manifest, its copies, and the real titles of the documents it made. It runs as
     * work, so it finishes even when the screen that asked has gone.
     */
    fun discardImport(jobId: String) {
        val request = OneTimeWorkRequestBuilder<MigrationImportWorker>()
            .setInputData(workDataOf(MigrationImportWorker.KEY_JOB to jobId, MigrationImportWorker.KEY_DISCARD to true))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            MigrationImportWorker.uniqueName(jobId),
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    /**
     * An import that stopped on a condition the person can fix and is still kept on the phone, or null. It is found from the
     * manifests and their work, so a screen opened after the app restarted can still offer Resume (A11b-023). Blocks on the work
     * lookup: call it off the main thread.
     */
    fun stoppedImport(): WorkProgress.Stopped? {
        val manager = WorkManager.getInstance(context)
        for (jobId in store.jobIds()) {
            val infos = manager.getWorkInfosForUniqueWork(MigrationImportWorker.uniqueName(jobId)).get()
            infos.firstNotNullOfOrNull { it.stoppedProgress() }?.let { return it }
        }
        return null
    }

    /** The state of the import with [id], as it changes. */
    fun watchImport(id: UUID): Flow<WorkProgress<MigrationOutcome>> =
        WorkManager.getInstance(context).getWorkInfoByIdFlow(id).map { info ->
            info?.stoppedProgress()
                ?: info?.toProgress { output -> output.toMigrationOutcome() }
                ?: WorkProgress.Failed
        }

    /** A failed import that said why it stopped, as the stop; null for any other result. */
    private fun WorkInfo.stoppedProgress(): WorkProgress.Stopped? {
        if (state != WorkInfo.State.FAILED) return null
        val reason = outputData.getString(MigrationImportWorker.KEY_STOP) ?: return null
        val jobId = outputData.getString(MigrationImportWorker.KEY_JOB) ?: return null
        val stop = runCatching { MigrationStoppedException.Reason.valueOf(reason) }.getOrNull() ?: return null
        return WorkProgress.Stopped(stop, jobId)
    }

    /**
     * Queues the export of the whole library into the folder [treeUri] names. The grant to write there is kept, so a worker
     * started later can still write.
     *
     * The export is one unique work. While a copy is queued or running, a second start is not a second copy: it joins the one
     * that is running, which is the one [watchExport] follows.
     */
    fun startExport(treeUri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        val request = OneTimeWorkRequestBuilder<LibraryExportWorker>()
            .setInputData(workDataOf(LibraryExportWorker.KEY_TREE to treeUri.toString()))
            // The work chip's job for a library export (Milestone R, P2).
            .apply { WorkTags.tags(WorkKind.EXPORT).forEach { addTag(it) } }
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(LibraryExportWorker.UNIQUE_NAME, ExistingWorkPolicy.KEEP, request)
    }

    /**
     * Stops the export that is queued or running (R12b-014). The worker's coroutine is cancelled, and the exporter removes what it had
     * written into the folder before it ends ([LibraryExporter.export]). Does nothing when no export is running.
     */
    fun cancelExport() {
        WorkManager.getInstance(context).cancelUniqueWork(LibraryExportWorker.UNIQUE_NAME)
    }

    /**
     * The export as it changes: the copy that is running or queued, or the one that last finished. Null when there has been none.
     * It follows the unique work, not an id, so a screen that opens while a copy runs can show it.
     */
    fun watchExport(): Flow<WorkProgress<LibraryExportOutcome>?> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(LibraryExportWorker.UNIQUE_NAME).map { infos ->
            (infos.firstOrNull { !it.state.isFinished } ?: infos.firstOrNull())?.toProgress { output -> output.toExportOutcome() }
        }

    private fun <T> WorkInfo.toProgress(decode: (Data) -> T): WorkProgress<T> = when (state) {
        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> WorkProgress.Queued

        WorkInfo.State.RUNNING -> WorkProgress.Running(
            progress.getInt(MigrationImportWorker.KEY_DONE, 0),
            progress.getInt(MigrationImportWorker.KEY_TOTAL, 0),
        )

        WorkInfo.State.SUCCEEDED -> WorkProgress.Finished(decode(outputData))

        WorkInfo.State.FAILED -> WorkProgress.Failed

        WorkInfo.State.CANCELLED -> WorkProgress.Cancelled
    }

    private fun Data.toMigrationOutcome(): MigrationOutcome = MigrationOutcome(
        documents = getInt(MigrationImportWorker.KEY_DOCUMENTS, 0),
        importedFiles = getInt(MigrationImportWorker.KEY_IMPORTED, 0),
        skipped = getInt(MigrationImportWorker.KEY_SKIPPED, 0),
        names = getStringArray(MigrationImportWorker.KEY_NAMES).orEmpty().toList(),
        folderName = getString(MigrationImportWorker.KEY_FOLDER)?.takeIf { it.isNotEmpty() },
    )

    private fun Data.toExportOutcome(): LibraryExportOutcome = LibraryExportOutcome(
        documents = getInt(LibraryExportWorker.KEY_DOCUMENTS, 0),
        skipped = getInt(LibraryExportWorker.KEY_SKIPPED, 0),
        names = getStringArray(LibraryExportWorker.KEY_NAMES).orEmpty().toList(),
    )
}

/**
 * The names a finished job hands back in its output data. WorkManager caps that data at 10 KB, so the list is cut by its
 * bytes, not its count: the counts travel separately, and a long list only loses the names past the budget.
 */
internal fun namesForOutput(names: List<String>): Array<String> {
    val kept = ArrayList<String>()
    var bytes = 0
    for (name in names) {
        val size = name.toByteArray(Charsets.UTF_8).size + NAME_OVERHEAD_BYTES
        if (bytes + size > NAME_BUDGET_BYTES) break
        kept += name
        bytes += size
    }
    return kept.toTypedArray()
}

private const val NAME_BUDGET_BYTES = 6 * 1024
private const val NAME_OVERHEAD_BYTES = 8

/**
 * Runs one migration import as a foreground worker (FR-LIB-018). It shows its progress in the notification shade, and it can be
 * resumed: the manifest says what is done (see [MigrationImporter]).
 */
class MigrationImportWorker(
    context: Context,
    params: WorkerParameters,
    private val importer: MigrationImporter,
    private val notifications: MigrationNotifications,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val jobId = inputData.getString(KEY_JOB) ?: return Result.failure()
        if (inputData.getBoolean(KEY_DISCARD, false)) {
            importer.discard(jobId)
            return Result.success()
        }
        runCatching { setForeground(notifications.importProgress(0, 0)) }
        val outcome: MigrationOutcome? = try {
            importer.run(jobId) { done, total ->
                report(done, total, notifications.importProgress(done, total))
            }
        } catch (cancelled: CancellationException) {
            // The person stopped it: nothing will resume it, so its manifest and extracted files (a ZIP can be gigabytes) go
            // now. A stop by the system (a time limit, a constraint) is resumed by WorkManager, so its files stay.
            // `stopReason` is marked API 31, but WorkManager keeps the reason itself on every version: a cancel passes
            // STOP_REASON_CANCELLED_BY_APP to the worker on API 26 too (Processor.stopAndCancelWork), so the check holds there.
            @SuppressLint("NewApi")
            val reason = stopReason
            if (reason == WorkInfo.STOP_REASON_CANCELLED_BY_APP) importer.discard(jobId)
            throw cancelled
        } catch (failure: Exception) {
            // Whatever the failure, the manifest holds the last batch that was saved, so trying again continues from it.
            // A source that has gone (a ZIP whose permission was lost) fails every time, so the tries are counted. After the
            // last one the import is reported as failed and its files are removed: no code resumes a failed import, and the
            // extracted copy would otherwise stay in the app's storage for good.
            OsLog.w("Migration", "import stopped: ${failure::class.simpleName}; attempt ${runAttemptCount + 1} of $MAX_ATTEMPTS")
            // The person pressed Stop: the manifest and copies are kept, and the stop is reported at once, not retried (A11a-011).
            if (failure is MigrationStoppedException && failure.reason == MigrationStoppedException.Reason.STOPPED_BY_PERSON) {
                return Result.failure(workDataOf(KEY_JOB to jobId, KEY_STOP to failure.reason.name))
            }
            if (runAttemptCount + 1 < MAX_ATTEMPTS) return Result.retry()
            // A stop the person can fix (folder access, free space) keeps the manifest and its copies, and says why, so Resume
            // continues the import from the last batch saved (A11b-023). Any other failure is discarded, as before.
            if (failure is MigrationStoppedException) {
                return Result.failure(workDataOf(KEY_JOB to jobId, KEY_STOP to failure.reason.name))
            }
            importer.discard(jobId)
            return Result.failure()
        }
        if (outcome == null) return Result.failure()
        return Result.success(
            workDataOf(
                KEY_DOCUMENTS to outcome.documents,
                KEY_IMPORTED to outcome.importedFiles,
                KEY_SKIPPED to outcome.skipped,
                KEY_NAMES to namesForOutput(outcome.names),
                KEY_FOLDER to (outcome.folderName ?: ""),
            ),
        )
    }

    private fun report(done: Int, total: Int, notice: ForegroundInfo) {
        // The worker's own keys and the ledger's, in one write (setProgress replaces the whole data; Milestone R, P2).
        setProgressAsync(workDataOf(KEY_DONE to done, KEY_TOTAL to total, *WorkTags.progress(done, total)))
        runCatching { setForegroundAsync(notice) }
    }

    companion object {
        const val KEY_JOB = "job"

        /** Input: discard the import's manifest and copies instead of running it (see [MigrationScheduler.discardImport]). */
        const val KEY_DISCARD = "discard"

        /** Output of a stopped import: the [MigrationStoppedException.Reason] name. */
        const val KEY_STOP = "stop"

        /** Tries before an import that keeps failing is reported as failed, and its manifest and files are removed. */
        const val MAX_ATTEMPTS = 4
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_DOCUMENTS = "documents"
        const val KEY_IMPORTED = "imported"
        const val KEY_SKIPPED = "skipped"
        const val KEY_NAMES = "names"
        const val KEY_FOLDER = "folder"

        /** The unique-work name for [jobId]: one worker per import. */
        fun uniqueName(jobId: String): String = "migration-import-$jobId"

        /** Builds the worker from the app's graph; null while the graph is not ready, which WorkManager treats as "try later". */
        fun resolver(importer: () -> MigrationImporter?): WorkerResolver = WorkerResolver { context, params ->
            importer()?.let { MigrationImportWorker(context, params, it, MigrationNotifications(context)) }
        }
    }
}

/** Runs one library export as a foreground worker (FR-LIB-019). An export is not resumed: a stopped one is started again. */
class LibraryExportWorker(
    context: Context,
    params: WorkerParameters,
    private val exporter: LibraryExporter,
    private val notifications: MigrationNotifications,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val tree = inputData.getString(KEY_TREE)?.let(Uri::parse) ?: return Result.failure()
        runCatching { setForeground(notifications.exportProgress(0, 0)) }
        val outcome: LibraryExportOutcome = try {
            exporter.export(tree) { done, total ->
                setProgressAsync(
                    workDataOf(
                        MigrationImportWorker.KEY_DONE to done,
                        MigrationImportWorker.KEY_TOTAL to total,
                        *WorkTags.progress(done, total),
                    ),
                )
                runCatching { setForegroundAsync(notifications.exportProgress(done, total)) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            OsLog.w("Export", "library export stopped: ${failure::class.simpleName}")
            return Result.failure()
        }
        return Result.success(
            workDataOf(
                KEY_DOCUMENTS to outcome.documents,
                KEY_SKIPPED to outcome.skipped,
                KEY_NAMES to namesForOutput(outcome.names),
            ),
        )
    }

    companion object {
        /** The one export that may run at a time; see [MigrationScheduler.startExport]. */
        const val UNIQUE_NAME = "library-export"
        const val KEY_TREE = "tree"
        const val KEY_DOCUMENTS = "documents"
        const val KEY_SKIPPED = "skipped"
        const val KEY_NAMES = "names"

        /** Builds the worker from the app's graph; null while the graph is not ready. */
        fun resolver(exporter: () -> LibraryExporter?): WorkerResolver = WorkerResolver { context, params ->
            exporter()?.let { LibraryExportWorker(context, params, it, MigrationNotifications(context)) }
        }
    }
}

/**
 * The foreground notice for a migration or export in progress, on a channel of its own (FR-LIB-018).
 *
 * Low importance and no sound: the person started it and can see it in the shade, and it is not a thing to be interrupted by.
 */
class MigrationNotifications(private val context: Context) {
    fun importProgress(done: Int, total: Int): ForegroundInfo =
        progress(IMPORT_NOTIFICATION_ID, context.getString(R.string.os_feature_migration_impl_notify_import), done, total)

    fun exportProgress(done: Int, total: Int): ForegroundInfo =
        progress(EXPORT_NOTIFICATION_ID, context.getString(R.string.os_feature_migration_impl_notify_export), done, total)

    @SuppressLint("SpecifyForegroundServiceType") // Pre-Q branch has no service type; the Q+ branch sets DATA_SYNC.
    private fun progress(id: Int, title: String, done: Int, total: Int): ForegroundInfo {
        ensureChannel()
        val text = if (total > 0) {
            context.getString(R.string.os_feature_migration_impl_notify_progress, done, total)
        } else {
            context.getString(R.string.os_feature_migration_impl_notify_starting)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(total, done, total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, notification)
        }
    }

    private fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    context.getString(R.string.os_feature_migration_impl_channel_name),
                    android.app.NotificationManager.IMPORTANCE_LOW,
                ).apply { description = context.getString(R.string.os_feature_migration_impl_channel_desc) },
            )
        }
    }

    companion object {
        const val CHANNEL = "migration-progress"
        // Above the upload results' range (4300 to 14299), so no result can replace the progress notice.
        const val IMPORT_NOTIFICATION_ID = 14600
        const val EXPORT_NOTIFICATION_ID = 14601
    }
}
