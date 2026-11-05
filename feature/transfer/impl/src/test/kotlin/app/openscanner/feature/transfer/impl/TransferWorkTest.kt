// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import app.openscanner.core.domain.work.FailReason
import app.openscanner.core.domain.work.WorkAction
import app.openscanner.core.domain.work.WorkCount
import app.openscanner.core.domain.work.WorkKind
import app.openscanner.core.domain.work.WorkState
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The send-to-a-computer session as work-chip rows (Milestone R, P2): which phases are work, and what each row says. */
class TransferWorkTest {
    @Test
    fun choosing_documents_and_ending_on_purpose_are_not_work() {
        assertThat(transferWorkItems(TransferPhase.Idle)).isEmpty()
        assertThat(transferWorkItems(TransferPhase.Ended(TransferEnd.STOPPED))).isEmpty()
        assertThat(transferWorkItems(TransferPhase.Ended(TransferEnd.TIME_LIMIT))).isEmpty()
    }

    @Test
    fun exporting_is_a_running_transfer_job_that_offers_stop() {
        val items = transferWorkItems(TransferPhase.Preparing)

        assertThat(items).hasSize(1)
        assertThat(items.single().kind).isEqualTo(WorkKind.TRANSFER)
        assertThat(items.single().state).isEqualTo(WorkState.Running)
        assertThat(items.single().actions).containsExactly(WorkAction.STOP)
    }

    @Test
    fun serving_counts_the_downloads_out_of_the_documents_offered() {
        val serving = TransferPhase.Serving(
            url = "https://192.168.1.2:8080",
            pin = "123456",
            fingerprint = "3F:9A",
            offered = listOf("Invoice.pdf", "Letter.pdf", "Form.pdf"),
            downloads = 1,
        )

        val item = transferWorkItems(serving).single()

        assertThat(item.progress).isEqualTo(WorkCount(done = 1, total = 3))
        assertThat(item.actions).containsExactly(WorkAction.STOP)
    }

    @Test
    fun a_session_with_nothing_offered_has_no_number_to_show() {
        val serving = TransferPhase.Serving(url = "https://x", pin = "000000", fingerprint = "", offered = emptyList(), downloads = 0)

        assertThat(transferWorkItems(serving).single().progress).isNull()
    }

    @Test
    fun a_lost_wifi_is_a_connection_failure_that_stays_in_the_sheet_without_an_action() {
        val item = transferWorkItems(TransferPhase.Ended(TransferEnd.WIFI_LOST)).single()

        assertThat(item.state).isEqualTo(WorkState.Failed(FailReason.NO_CONNECTION))
        assertThat(item.actions).isEmpty()
    }

    @Test
    fun a_refused_pin_is_a_refusal_and_a_failed_start_is_unknown() {
        assertThat(transferWorkItems(TransferPhase.Ended(TransferEnd.TOO_MANY_PINS)).single().state)
            .isEqualTo(WorkState.Failed(FailReason.REFUSED))
        assertThat(transferWorkItems(TransferPhase.Ended(TransferEnd.START_FAILED)).single().state)
            .isEqualTo(WorkState.Failed(FailReason.UNKNOWN))
    }

    @Test
    fun the_session_is_one_job_under_the_transfer_source() {
        val key = transferWorkItems(TransferPhase.Preparing).single().key

        assertThat(key).startsWith("transfer:")
    }
}
