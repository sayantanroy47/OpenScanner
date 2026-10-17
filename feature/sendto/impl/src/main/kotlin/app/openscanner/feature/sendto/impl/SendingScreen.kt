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
import androidx.compose.material3.LinearProgressIndicator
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
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsScreen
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

    OsScreen(
        title = stringResource(R.string.os_feature_sendto_impl_sending_title),
        modifier = modifier,
        trailing = {
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_close),
                onClick = onBack,
            )
        },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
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
                            destination = state.destinations.firstOrNull { it.id == job.destinationId }
                                ?.label(context)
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
    destination: String,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
) {
    val stateText = stateLabel(job.state)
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
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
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
            if (job.state == UploadJobState.FAILED || job.state == UploadJobState.CANCELLED ||
                job.state == UploadJobState.NEEDS_SIGN_IN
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
        ReasonKeys.FOLDER_NOT_CHOSEN -> R.string.os_feature_sendto_impl_reason_no_folder
        ReasonKeys.FOLDER_PERMISSION_LOST -> R.string.os_feature_sendto_impl_reason_folder_permission
        ReasonKeys.FOLDER_WRITE_FAILED, ReasonKeys.FOLDER_VERIFY_FAILED -> R.string.os_feature_sendto_impl_reason_folder_write
        ReasonKeys.EGRESS_BLOCKED -> R.string.os_feature_sendto_impl_reason_blocked
        else -> R.string.os_feature_sendto_impl_reason_generic
    },
)
