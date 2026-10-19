// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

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
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            MigrationImportWorker.uniqueName(job.jobId),
            ExistingWorkPolicy.KEEP,
            request,
        )
        return request.id
    }

    /** The state of the import with [id], as it changes. */
    fun watchImport(id: UUID): Flow<WorkProgress<MigrationOutcome>> =
        WorkManager.getInstance(context).getWorkInfoByIdFlow(id).map { info ->
            info?.toProgress { output -> output.toMigrationOutcome() } ?: WorkProgress.Failed
        }

    /**
     * Queues the export of the whole library into the folder [treeUri] names. The grant to write there is kept, so a worker
     * started later can still write.
     */
    fun startExport(treeUri: Uri): UUID {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        val request = OneTimeWorkRequestBuilder<LibraryExportWorker>()
            .setInputData(workDataOf(LibraryExportWorker.KEY_TREE to treeUri.toString()))
            .build()
        WorkManager.getInstance(context).enqueue(request)
        return request.id
    }

    /** The state of the export with [id], as it changes. */
    fun watchExport(id: UUID): Flow<WorkProgress<LibraryExportOutcome>> =
        WorkManager.getInstance(context).getWorkInfoByIdFlow(id).map { info ->
            info?.toProgress { output -> output.toExportOutcome() } ?: WorkProgress.Failed
        }

    private fun <T> WorkInfo.toProgress(decode: (Data) -> T): WorkProgress<T> = when (state) {
        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> WorkProgress.Queued
        WorkInfo.State.RUNNING -> WorkProgress.Running(
            progress.getInt(MigrationImportWorker.KEY_DONE, 0),
            progress.getInt(MigrationImportWorker.KEY_TOTAL, 0),
        )
        WorkInfo.State.SUCCEEDED -> WorkProgress.Finished(decode(outputData))
        WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> WorkProgress.Failed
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
        runCatching { setForeground(notifications.importProgress(0, 0)) }
        val outcome: MigrationOutcome? = try {
            importer.run(jobId) { done, total ->
                report(done, total, notifications.importProgress(done, total))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Whatever the failure, the manifest holds the last batch that was saved, so trying again continues from it.
            OsLog.w("Migration", "import stopped: ${failure::class.simpleName}; retrying")
            return Result.retry()
        }
        if (outcome == null) return Result.failure()
        return Result.success(
            workDataOf(
                KEY_DOCUMENTS to outcome.documents,
                KEY_IMPORTED to outcome.importedFiles,
                KEY_SKIPPED to outcome.skipped,
                KEY_NAMES to outcome.names.toTypedArray(),
                KEY_FOLDER to (outcome.folderName ?: ""),
            ),
        )
    }

    private fun report(done: Int, total: Int, notice: ForegroundInfo) {
        setProgressAsync(workDataOf(KEY_DONE to done, KEY_TOTAL to total))
        runCatching { setForegroundAsync(notice) }
    }

    companion object {
        const val KEY_JOB = "job"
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
                setProgressAsync(workDataOf(MigrationImportWorker.KEY_DONE to done, MigrationImportWorker.KEY_TOTAL to total))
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
                KEY_NAMES to outcome.names.toTypedArray(),
            ),
        )
    }

    companion object {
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
