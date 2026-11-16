// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.domain.work.FailReason
import app.openscanner.core.domain.work.WaitReason
import app.openscanner.core.domain.work.WorkAction
import app.openscanner.core.domain.work.WorkCount
import app.openscanner.core.domain.work.WorkDocument
import app.openscanner.core.domain.work.WorkItem
import app.openscanner.core.domain.work.WorkKind
import app.openscanner.core.domain.work.WorkLedger
import app.openscanner.core.domain.work.WorkReporter
import app.openscanner.core.domain.work.WorkState
import app.openscanner.feature.sendto.api.ReasonKeys
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * The send queue's rows in the work ledger (Milestone R, the R.1 `WorkLedger`, P2): every send that has not been cancelled, as one job
 * of kind [WorkKind.SENDING]. A send is not a WorkManager job of its own (its workers carry no `os.work.*` tag), so it reports here and
 * is listed once.
 */
@ContributesIntoSet(AppScope::class, binding = binding<WorkReporter>())
@SingleIn(AppScope::class)
@Inject
class SendWorkReporter(
    private val queue: UploadQueueRepository,
    private val sendQueue: SendQueue,
    private val settings: TypedSettingsStore<SendToSettings>,
) : WorkReporter {
    override val source: String = SOURCE

    override val items: Flow<List<WorkItem>> = combine(queue.observeAll(), settings.flow) { jobs, current ->
        jobs.mapNotNull { SendWork.itemOf(it, wifiOnly = current.wifiOnly, chargingOnly = current.chargingOnly) }
    }

    /** Stop, Send now and Try again, each carried out by the send queue, which refuses what the row no longer allows. */
    override suspend fun perform(item: WorkItem, action: WorkAction): Boolean {
        val id = item.key.substringAfter(WorkLedger.KEY_SEPARATOR).toLongOrNull() ?: return false
        return when (action) {
            WorkAction.STOP -> sendQueue.cancel(id) != null
            WorkAction.SEND_NOW -> sendQueue.sendNow(id)
            WorkAction.TRY_AGAIN -> sendQueue.retry(id).let { it !is SendRequest.NoDocument && it !is SendRequest.NoDestination }
        }
    }

    companion object {
        /** The ledger's source name for sends: the prefix of every key this reporter makes. */
        const val SOURCE = "send"
    }
}

/** The mapping from a queue row to a ledger item, as a pure rule, so the sheet's words are tested without WorkManager or a database. */
internal object SendWork {
    /** The ledger item for [job], or null when the row was cancelled, which the ledger does not list. */
    fun itemOf(job: UploadJob, wifiOnly: Boolean, chargingOnly: Boolean): WorkItem? {
        val state: WorkState = when (job.state) {
            UploadJobState.CANCELLED -> return null
            UploadJobState.QUEUED -> WorkState.Queued
            UploadJobState.RUNNING -> WorkState.Running
            UploadJobState.WAITING -> WorkState.Waiting(waitReason(job, wifiOnly, chargingOnly))
            UploadJobState.NEEDS_SIGN_IN -> WorkState.Failed(FailReason.SIGN_IN)
            UploadJobState.FAILED -> WorkState.Failed(failReasonOf(job.reasonKey))
            UploadJobState.SENT -> WorkState.Done(job.updatedAt)
        }
        return WorkItem(
            key = WorkLedger.keyOf(SendWorkReporter.SOURCE, job.id.toString()),
            kind = WorkKind.SENDING,
            state = state,
            document = WorkDocument(job.documentId, title = titleOf(job.displayName)),
            progress = progressOf(job),
            actions = actionsOf(job.state),
            updatedAt = job.updatedAt,
        )
    }

    /** What the sheet offers: Stop while a send can still be stopped, Send now while it waits, Try again once it has failed. */
    fun actionsOf(state: UploadJobState): Set<WorkAction> = when (state) {
        UploadJobState.QUEUED, UploadJobState.RUNNING -> setOf(WorkAction.STOP)
        UploadJobState.WAITING -> setOf(WorkAction.STOP, WorkAction.SEND_NOW)
        UploadJobState.NEEDS_SIGN_IN, UploadJobState.FAILED -> setOf(WorkAction.TRY_AGAIN)
        UploadJobState.SENT, UploadJobState.CANCELLED -> emptySet()
    }

    /**
     * Why a waiting send waits. A send the service asked to retry says so; otherwise the constraints the settings put on it decide:
     * Wi-Fi first, then charging, then any connection.
     */
    fun waitReason(job: UploadJob, wifiOnly: Boolean, chargingOnly: Boolean): WaitReason = when {
        job.reasonKey != null || job.nextAttemptAt != null -> WaitReason.RETRY
        wifiOnly -> WaitReason.WIFI
        chargingOnly -> WaitReason.CHARGING
        else -> WaitReason.NETWORK
    }

    /** The ledger's reason for a failed send, from the queue's own reason key. An absent key is unknown; any other unlisted key is a refusal. */
    fun failReasonOf(key: String?): FailReason = when {
        key == null -> FailReason.UNKNOWN

        key == SendQueue.REASON_DOCUMENT_GONE || key == SendQueue.REASON_DESTINATION_GONE -> FailReason.NOT_FOUND

        key == SendQueue.REASON_SIGN_IN || key == SendQueue.REASON_PASSWORD_MISSING ||
            key == ReasonKeys.FOLDER_PERMISSION_LOST -> FailReason.SIGN_IN

        // A folder that is gone is chosen again, the same action as a folder not chosen yet.
        key == ReasonKeys.FOLDER_NOT_CHOSEN || key == ReasonKeys.FOLDER_GONE -> FailReason.NO_FOLDER

        key.endsWith("storage_full") -> FailReason.NO_SPACE

        key.endsWith("network") -> FailReason.NO_CONNECTION

        // The queue's own reasons: no destination answered, so "the destination said no" would be untrue for each of them.
        key == SendQueue.REASON_EXPORT_FAILED || key == SendQueue.REASON_FORMAT_NOT_SENDABLE ||
            key == SendQueue.REASON_GAVE_UP || key == SendQueue.REASON_PROFILE_GONE ||
            key == SendQueue.REASON_PROTECT_FAILED || key == SendQueue.REASON_MOVE_FAILED -> FailReason.UNKNOWN

        else -> FailReason.REFUSED
    }

    /** The share of the bytes sent, as a count out of 100, for a send that is running; null before its size is known. */
    fun progressOf(job: UploadJob): WorkCount? {
        if (job.state != UploadJobState.RUNNING || job.bytesTotal <= 0L) return null
        val percent = (job.bytesDone * 100 / job.bytesTotal).coerceIn(0L, 100L).toInt()
        return WorkCount(done = percent, total = 100)
    }

    /** The file's name without its extension: the row names the document, and an extension does not show on a primary surface. */
    fun titleOf(displayName: String): String = displayName.substringBeforeLast('.', displayName)
}
