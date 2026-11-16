// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsProgressBar
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.work.WaitReason
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.osViewModel
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.impl.R

/**
 * The Sending list (FR-SND-007): every send, with where it is going, how far it has got, and what went wrong (FR-SND-007 says
 * "per-document status").
 *
 * A row says what the state means in words, never only its name, and a failure says its reason. Retry is offered where a
 * person can act on the send; a send that is only waiting for the network or for its backoff can be cancelled but not retried,
 * because the queue will do that itself.
 */
@Composable
fun SendingScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val viewModel = osViewModel<SendingViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    OsWorkbenchListFrame(
        title = stringResource(R.string.os_feature_sendto_impl_sending_title),
        onBack = onBack,
        modifier = modifier,
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            state.messageKey?.let { key ->
                Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                    SendOutcomeText(key)
                }
            }
            when {
                !state.loaded -> Unit

                state.jobs.isEmpty() -> OsEmptyState(
                    title = stringResource(R.string.os_feature_sendto_impl_sending_empty_title),
                    message = stringResource(R.string.os_feature_sendto_impl_sending_empty_message),
                )

                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(state.jobs, key = { it.id }) { job ->
                        SendingRow(
                            job = job,
                            wifiOnly = state.wifiOnly,
                            chargingOnly = state.chargingOnly,
                            destination = state.profileNames[job.destinationId]
                                ?: state.destinations.firstOrNull { it.id == job.destinationId }?.label(context)
                                ?: job.destinationId,
                            onRetry = { viewModel.retry(job.id) },
                            onCancel = { viewModel.cancel(job.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SendingRow(
    job: UploadJob,
    wifiOnly: Boolean,
    chargingOnly: Boolean,
    destination: String,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
) {
    // A waiting send says which wait it is in, so a Wi-Fi or charging hold is not taken for a retry timer.
    val stateText = if (job.state == UploadJobState.WAITING) {
        stringResource(waitingLabelRes(SendWork.waitReason(job, wifiOnly, chargingOnly)))
    } else {
        stateLabel(job.state)
    }
    val reason = job.reasonKey?.let { reasonLabel(it) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(
            text = job.displayName,
            style = MaterialTheme.typography.bodyLarge,
            color = OsTheme.colors.ink,
        )
        Text(
            text = stringResource(R.string.os_feature_sendto_impl_sending_destination, destination, stateText),
            style = MaterialTheme.typography.bodyMedium,
            color = OsTheme.colors.inkFaint,
        )
        if (job.state == UploadJobState.RUNNING) {
            job.progress?.let { fraction ->
                Spacer(Modifier.height(6.dp))
                OsProgressBar(fraction = fraction)
            }
        }
        if (reason != null) {
            Text(
                text = reason,
                style = MaterialTheme.typography.bodyMedium,
                color = if (job.state == UploadJobState.FAILED) OsTheme.colors.error else OsTheme.colors.inkFaint,
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // A sent send whose move to its folder failed offers Try again, which moves it (see SendingViewModel.retry).
            if (job.state == UploadJobState.FAILED || job.state == UploadJobState.CANCELLED ||
                job.state == UploadJobState.NEEDS_SIGN_IN ||
                (job.state == UploadJobState.SENT && job.reasonKey == SendQueue.REASON_MOVE_FAILED)
            ) {
                OsTextButton(text = stringResource(R.string.os_feature_sendto_impl_sending_retry), onClick = onRetry)
            }
            if (!job.state.isTerminal) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_sendto_impl_sending_cancel),
                    onClick = onCancel,
                    color = OsTheme.colors.inkFaint,
                )
            }
        }
    }
}

@Composable
private fun stateLabel(state: UploadJobState): String = stringResource(
    when (state) {
        UploadJobState.QUEUED -> R.string.os_feature_sendto_impl_state_queued
        UploadJobState.RUNNING -> R.string.os_feature_sendto_impl_state_running
        UploadJobState.WAITING -> R.string.os_feature_sendto_impl_state_waiting
        UploadJobState.NEEDS_SIGN_IN -> R.string.os_feature_sendto_impl_state_sign_in
        UploadJobState.SENT -> R.string.os_feature_sendto_impl_state_sent
        UploadJobState.FAILED -> R.string.os_feature_sendto_impl_state_failed
        UploadJobState.CANCELLED -> R.string.os_feature_sendto_impl_state_cancelled
    },
)

/** The words for a waiting send, by the wait it is in (see [SendWork.waitReason]). */
internal fun waitingLabelRes(reason: WaitReason): Int = when (reason) {
    WaitReason.WIFI -> R.string.os_feature_sendto_impl_state_waiting_wifi
    WaitReason.CHARGING -> R.string.os_feature_sendto_impl_state_waiting_charging
    WaitReason.NETWORK -> R.string.os_feature_sendto_impl_state_waiting_network
    WaitReason.RETRY, WaitReason.SIGN_IN, WaitReason.OTHER -> R.string.os_feature_sendto_impl_state_waiting
}

/**
 * The reason keys the Google destinations record (destinations/drive, `DriveReasons`). They are repeated here, because this module
 * does not depend on the destination; the values must stay the same.
 */
private const val GOOGLE_DOCS_NO_TEXT = "docs_no_text"
private const val GOOGLE_SHEETS_NO_TABLE = "sheets_no_table"

/**
 * The words for a cloud service's own reason key (`<service>_<reason>`, M7 7.1 and 7.4): each destination names its reasons after
 * itself, and they fall into the same few cases. A key in none of them reads as the generic failure.
 */
private fun cloudReason(key: String): Int {
    val reason = key.substringAfter('_', missingDelimiterValue = "")
    return when (reason) {
        "network" -> R.string.os_feature_sendto_impl_reason_cloud_network
        "rate_limited" -> R.string.os_feature_sendto_impl_reason_cloud_rate
        "unavailable" -> R.string.os_feature_sendto_impl_reason_cloud_unavailable
        "storage_full" -> R.string.os_feature_sendto_impl_reason_cloud_storage
        "path_refused", "name_refused", "name_taken" -> R.string.os_feature_sendto_impl_reason_cloud_name
        "refused", "bad_reply", "rejected" -> R.string.os_feature_sendto_impl_reason_cloud_refused
        "client_refused" -> R.string.os_feature_sendto_impl_reason_client_refused
        "token_rejected" -> R.string.os_feature_sendto_impl_reason_sign_in
        "not_chosen" -> R.string.os_feature_sendto_impl_reason_cloud_not_chosen
        "file_missing" -> R.string.os_feature_sendto_impl_reason_export_failed
        "conflict", "session_expired", "folder_gone", "location_gone" -> R.string.os_feature_sendto_impl_reason_cloud_retry
        else -> R.string.os_feature_sendto_impl_reason_generic
    }
}

/** The words for a reason key the queue recorded. An unknown key says the send could not be completed, rather than showing the key. */
@Composable
private fun reasonLabel(key: String): String = stringResource(
    when (key) {
        SendQueue.REASON_DESTINATION_GONE -> R.string.os_feature_sendto_impl_reason_destination_gone
        SendQueue.REASON_DOCUMENT_GONE -> R.string.os_feature_sendto_impl_reason_document_gone
        SendQueue.REASON_EXPORT_FAILED -> R.string.os_feature_sendto_impl_reason_export_failed
        SendQueue.REASON_FORMAT_NOT_SENDABLE -> R.string.os_feature_sendto_impl_reason_format
        SendQueue.REASON_SIGN_IN -> R.string.os_feature_sendto_impl_reason_sign_in
        SendQueue.REASON_GAVE_UP -> R.string.os_feature_sendto_impl_reason_gave_up
        SendQueue.REASON_PROFILE_GONE -> R.string.os_feature_sendto_impl_reason_profile_gone
        SendQueue.REASON_PASSWORD_MISSING -> R.string.os_feature_sendto_impl_reason_password_missing
        SendQueue.REASON_PROTECT_FAILED -> R.string.os_feature_sendto_impl_reason_protect_failed
        SendQueue.REASON_MOVE_FAILED -> R.string.os_feature_sendto_impl_reason_move_failed
        ReasonKeys.NOT_ALLOWED -> R.string.os_feature_sendto_impl_reason_not_allowed
        GOOGLE_DOCS_NO_TEXT -> R.string.os_feature_sendto_impl_reason_docs_no_text
        GOOGLE_SHEETS_NO_TABLE -> R.string.os_feature_sendto_impl_reason_sheets_no_table
        ReasonKeys.FOLDER_NOT_CHOSEN -> R.string.os_feature_sendto_impl_reason_no_folder
        ReasonKeys.FOLDER_PERMISSION_LOST -> R.string.os_feature_sendto_impl_reason_folder_permission
        ReasonKeys.FOLDER_GONE -> R.string.os_feature_sendto_impl_reason_folder_gone
        ReasonKeys.FOLDER_STORAGE_FULL -> R.string.os_feature_sendto_impl_reason_folder_storage_full
        ReasonKeys.FOLDER_WRITE_FAILED, ReasonKeys.FOLDER_VERIFY_FAILED -> R.string.os_feature_sendto_impl_reason_folder_write
        ReasonKeys.EGRESS_BLOCKED -> R.string.os_feature_sendto_impl_reason_blocked
        "box_file_too_large" -> R.string.os_feature_sendto_impl_reason_file_too_large
        "sharepoint_no_library" -> R.string.os_feature_sendto_impl_reason_no_library
        "onenote_too_large" -> R.string.os_feature_sendto_impl_reason_onenote_too_large
        "notion_page_not_shared" -> R.string.os_feature_sendto_impl_reason_notion_page_not_shared
        "slack_missing_scope" -> R.string.os_feature_sendto_impl_reason_slack_missing_scope
        "slack_channel", "slack_channel_not_found" -> R.string.os_feature_sendto_impl_reason_slack_channel
        "slack_upload_refused" -> R.string.os_feature_sendto_impl_reason_slack_upload_refused
        else -> cloudReason(key)
    },
)
