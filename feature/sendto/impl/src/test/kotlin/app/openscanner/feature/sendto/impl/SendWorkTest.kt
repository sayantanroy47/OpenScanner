// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.domain.work.FailReason
import app.openscanner.core.domain.work.WaitReason
import app.openscanner.core.domain.work.WorkAction
import app.openscanner.core.domain.work.WorkCount
import app.openscanner.core.domain.work.WorkKind
import app.openscanner.core.domain.work.WorkState
import app.openscanner.feature.sendto.api.ReasonKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The send queue's rows as the work ledger lists them (Milestone R, R.1 `WorkLedger`): states, actions, reasons and the file name. */
class SendWorkTest {
    private fun job(
        state: UploadJobState,
        reasonKey: String? = null,
        nextAttemptAt: Long? = null,
        bytesDone: Long = 0,
        bytesTotal: Long = 0,
        displayName: String = "Invoice March.pdf",
    ) = UploadJob(
        id = 12L,
        documentId = "doc-1",
        destinationId = "folder",
        contentHash = "hash",
        displayName = displayName,
        state = state,
        inboxRemove = false,
        attempts = 1,
        remoteId = null,
        remoteSize = null,
        resumeToken = null,
        bytesDone = bytesDone,
        bytesTotal = bytesTotal,
        reasonKey = reasonKey,
        nextAttemptAt = nextAttemptAt,
        createdAt = 100L,
        updatedAt = 900L,
    )

    @Test
    fun `a send is listed as one sending job under the send source, named without its file extension`() {
        val item = SendWork.itemOf(job(UploadJobState.QUEUED), wifiOnly = true, chargingOnly = false)!!

        assertEquals("send:12", item.key)
        assertEquals(WorkKind.SENDING, item.kind)
        assertEquals("Invoice March", item.document?.title)
        assertEquals("doc-1", item.document?.id)
        assertEquals(900L, item.updatedAt)
    }

    @Test
    fun `a cancelled send is not listed`() {
        assertNull(SendWork.itemOf(job(UploadJobState.CANCELLED), wifiOnly = true, chargingOnly = false))
    }

    @Test
    fun `a queued or running send can be stopped, and nothing else`() {
        assertEquals(setOf(WorkAction.STOP), SendWork.actionsOf(UploadJobState.QUEUED))
        assertEquals(setOf(WorkAction.STOP), SendWork.actionsOf(UploadJobState.RUNNING))
    }

    @Test
    fun `a waiting send can be stopped or sent now, and a sent or cancelled one offers nothing`() {
        assertEquals(setOf(WorkAction.STOP, WorkAction.SEND_NOW), SendWork.actionsOf(UploadJobState.WAITING))
        assertEquals(emptySet<WorkAction>(), SendWork.actionsOf(UploadJobState.SENT))
        assertEquals(emptySet<WorkAction>(), SendWork.actionsOf(UploadJobState.CANCELLED))
    }

    @Test
    fun `a failed or signed-out send offers Try again`() {
        assertEquals(setOf(WorkAction.TRY_AGAIN), SendWork.actionsOf(UploadJobState.FAILED))
        assertEquals(setOf(WorkAction.TRY_AGAIN), SendWork.actionsOf(UploadJobState.NEEDS_SIGN_IN))
    }

    @Test
    fun `a send waiting for Wi-Fi, for charging, or for any connection says which`() {
        assertEquals(WaitReason.WIFI, SendWork.waitReason(job(UploadJobState.WAITING), wifiOnly = true, chargingOnly = true))
        assertEquals(WaitReason.CHARGING, SendWork.waitReason(job(UploadJobState.WAITING), wifiOnly = false, chargingOnly = true))
        assertEquals(WaitReason.NETWORK, SendWork.waitReason(job(UploadJobState.WAITING), wifiOnly = false, chargingOnly = false))
    }

    @Test
    fun `a send the service asked to retry says it will try again, whatever its constraints`() {
        val retry = job(UploadJobState.WAITING, reasonKey = "dropbox_rate_limited")

        assertEquals(WaitReason.RETRY, SendWork.waitReason(retry, wifiOnly = true, chargingOnly = false))
        assertEquals(
            WaitReason.RETRY,
            SendWork.waitReason(job(UploadJobState.WAITING, nextAttemptAt = 5L), wifiOnly = true, chargingOnly = false),
        )
    }

    @Test
    fun `a sent send is done at the time it was last updated`() {
        val item = SendWork.itemOf(job(UploadJobState.SENT), wifiOnly = true, chargingOnly = false)!!

        assertEquals(WorkState.Done(900L), item.state)
    }

    @Test
    fun `a sign-in the send needs is a failure the person handles`() {
        val item = SendWork.itemOf(job(UploadJobState.NEEDS_SIGN_IN), wifiOnly = true, chargingOnly = false)!!

        assertEquals(WorkState.Failed(FailReason.SIGN_IN), item.state)
    }

    @Test
    fun `a failed send's reason is the plain one its queue key names`() {
        assertEquals(FailReason.NOT_FOUND, SendWork.failReasonOf(SendQueue.REASON_DOCUMENT_GONE))
        assertEquals(FailReason.SIGN_IN, SendWork.failReasonOf(ReasonKeys.FOLDER_PERMISSION_LOST))
        assertEquals(FailReason.NO_SPACE, SendWork.failReasonOf("dropbox_storage_full"))
        assertEquals(FailReason.NO_CONNECTION, SendWork.failReasonOf("drive_network"))
        assertEquals(FailReason.UNKNOWN, SendWork.failReasonOf(null))
        assertEquals(FailReason.REFUSED, SendWork.failReasonOf("box_name_taken"))
    }

    @Test
    fun `a phone that is full, and a folder that is gone, are reported as those and not as a refusal`() {
        assertEquals(FailReason.NO_SPACE, SendWork.failReasonOf(ReasonKeys.FOLDER_STORAGE_FULL))
        assertEquals(FailReason.NO_FOLDER, SendWork.failReasonOf(ReasonKeys.FOLDER_GONE))
        assertEquals(FailReason.REFUSED, SendWork.failReasonOf("box_file_too_large"))
    }

    @Test
    fun `a waiting send in the Sending list names the wait it is in, and a retry timer is not called a Wi-Fi hold`() {
        assertEquals(R.string.os_feature_sendto_impl_state_waiting_wifi, waitingLabelRes(WaitReason.WIFI))
        assertEquals(R.string.os_feature_sendto_impl_state_waiting_charging, waitingLabelRes(WaitReason.CHARGING))
        assertEquals(R.string.os_feature_sendto_impl_state_waiting_network, waitingLabelRes(WaitReason.NETWORK))
        assertEquals(R.string.os_feature_sendto_impl_state_waiting, waitingLabelRes(WaitReason.RETRY))
        assertEquals(
            R.string.os_feature_sendto_impl_state_waiting_wifi,
            waitingLabelRes(SendWork.waitReason(job(UploadJobState.WAITING), wifiOnly = true, chargingOnly = false)),
        )
        assertEquals(
            R.string.os_feature_sendto_impl_state_waiting,
            waitingLabelRes(SendWork.waitReason(job(UploadJobState.WAITING, nextAttemptAt = 500L), wifiOnly = true, chargingOnly = false)),
        )
    }

    @Test
    fun `a send the queue gave up on, or could not protect, is not reported as the destination refusing it`() {
        assertEquals(FailReason.UNKNOWN, SendWork.failReasonOf(SendQueue.REASON_GAVE_UP))
        assertEquals(FailReason.UNKNOWN, SendWork.failReasonOf(SendQueue.REASON_PROTECT_FAILED))
        assertEquals(FailReason.UNKNOWN, SendWork.failReasonOf(SendQueue.REASON_MOVE_FAILED))
        assertEquals(FailReason.UNKNOWN, SendWork.failReasonOf(SendQueue.REASON_PROFILE_GONE))
    }

    @Test
    fun `a running send shows its share of the bytes sent, out of a hundred`() {
        val running = job(UploadJobState.RUNNING, bytesDone = 250, bytesTotal = 1_000)

        assertEquals(WorkCount(done = 25, total = 100), SendWork.progressOf(running))
        assertEquals(WorkState.Running, SendWork.itemOf(running, wifiOnly = true, chargingOnly = false)!!.state)
    }

    @Test
    fun `a queued send has no progress to show, since its size is not known yet`() {
        assertNull(SendWork.progressOf(job(UploadJobState.QUEUED, bytesDone = 0, bytesTotal = 0)))
    }
}
