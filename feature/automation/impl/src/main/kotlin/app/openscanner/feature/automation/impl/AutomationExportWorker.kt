// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker.Result
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.openscanner.core.common.OsLog
import kotlinx.coroutines.CancellationException
import java.util.UUID

/**
 * Runs one automation EXPORT as WorkManager work (M7 7.5, FR-WFL-004).
 *
 * A broadcast receiver is stopped by the system after a few seconds, and an export renders the whole document and then saves or
 * shares the file, which can take longer. So the receiver checks the request (the guard and the parser run first, as before) and
 * queues a valid export here, then returns at once. The work is expedited, so it starts at once and is not bound to the
 * receiver's time.
 *
 * Only the document, the format, the request id and the reply package are stored with the work. The automation key is checked
 * before the work is queued and is never written to WorkManager's database.
 *
 * WorkManager builds this worker from its constructor because it is not in the app's worker registry, which returns no worker for
 * a name it does not know. The worker reaches the automation through [AutomationHost], as the receivers do.
 */
class AutomationExportWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val host = applicationContext as? AutomationHost ?: return Result.failure()
        val request = requestFrom(inputData) ?: return Result.failure()
        return try {
            host.automationService.runQueuedExport(request)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Not retried: a retry could save or share the file a second time, and the reply app would be answered twice.
            OsLog.e(TAG, "automation export failed", failure)
            Result.failure()
        }
    }

    /** Android 8 to 11 run expedited work as a foreground job, so the notice is needed there; newer systems never ask for it. */
    override suspend fun getForegroundInfo(): ForegroundInfo = AutomationNotifications(applicationContext).exporting()

    companion object {
        private const val TAG = "Automation"
        private const val KEY_DOCUMENT_ID = "document_id"
        private const val KEY_FORMAT = "format"
        private const val KEY_REQUEST_ID = "request_id"
        private const val KEY_REPLY_PACKAGE = "reply_package"

        /**
         * Queues one export. Each request is its own work, so two requests run side by side, as two receivers did before.
         */
        fun enqueue(context: Context, command: AutomationCommand.Export, request: ParsedRequest) {
            val data = Data.Builder()
                .putString(KEY_DOCUMENT_ID, command.documentId)
                .putString(KEY_FORMAT, command.format.id)
            request.requestId?.let { data.putString(KEY_REQUEST_ID, it) }
            request.replyPackage?.let { data.putString(KEY_REPLY_PACKAGE, it) }
            val work: OneTimeWorkRequest = OneTimeWorkRequestBuilder<AutomationExportWorker>()
                .setInputData(data.build())
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            // A request the caller sends again (a retry after a slow reply, a double send) with the same request id, document and format
            // is one export: the work still pending or running is kept, so the reply app gets one file and one reply. Without a request
            // id nothing can be matched, so each such request is its own work.
            val name = "automation-export:${request.requestId ?: UUID.randomUUID()}:${command.documentId}:${command.format.id}"
            WorkManager.getInstance(context).enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, work)
        }

        /** The request the work was queued for, or null when the stored fields do not describe an export. */
        internal fun requestFrom(data: Data): ParsedRequest? {
            val documentId = data.getString(KEY_DOCUMENT_ID) ?: return null
            val format = data.getString(KEY_FORMAT)?.let { ExportKind.fromId(it) } ?: return null
            return ParsedRequest(
                command = AutomationCommand.Export(documentId, format),
                requestId = data.getString(KEY_REQUEST_ID),
                replyPackage = data.getString(KEY_REPLY_PACKAGE),
            )
        }
    }
}
