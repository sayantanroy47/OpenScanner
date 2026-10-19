// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.osViewModel
import app.openscanner.feature.sendto.api.IntentDestination
import app.openscanner.feature.sendto.api.MessageContext
import app.openscanner.feature.sendto.impl.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File

/**
 * The destinations on the share sheet (FR-SND-003, FR-SND-005, FR-SND-006): one button each, in the order the destinations give.
 *
 * An upload destination queues the file and says so in a line under the row. An intent destination (email) takes the exported file
 * into the person's own app: the file is built first, which is the same file the share sends, and its URIs go to that app.
 *
 * @param document the document, for the intent destinations' subject and body; null while it is loading, which hides the row.
 * @param buildArtifact builds the export the intent destinations attach. Returns null when it cannot be built.
 */
@Composable
fun SendTargetsRow(
    documentId: DocumentId,
    document: Document?,
    pageCount: Int,
    enabled: Boolean,
    buildArtifact: suspend () -> ExportArtifact?,
    onHandedOff: () -> Unit,
    scope: CoroutineScope,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<SendTargetsViewModel>(key = "send-targets")
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // The permission launcher is declared before the early return below, so the composable's hooks run in the same order every time.
    var waitingForPermission by remember { mutableStateOf<String?>(null) }
    val askForNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        // Asked once, the first time a send is queued. Whatever the answer, the send the person chose goes ahead; a refusal only means
        // the notifications for it are not shown.
        viewModel.markNotificationsAsked()
        waitingForPermission?.let { viewModel.send(documentId, it) }
        waitingForPermission = null
    }
    if ((state.targets.isEmpty() && state.profiles.isEmpty()) || document == null) return

    /** Queues the send to an upload destination or a profile, asking for notification permission the first time. */
    fun queueSend(destinationId: String) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (NotificationPermission.shouldAsk(Build.VERSION.SDK_INT, granted, state.notificationsAsked)) {
            waitingForPermission = destinationId
            askForNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.send(documentId, destinationId)
        }
    }

    Column(modifier.fillMaxWidth().padding(top = OsSpacing.sm)) {
        if (state.profiles.isNotEmpty()) {
            SheetLabel(text = stringResource(R.string.os_feature_sendto_impl_profiles_label))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
            ) {
                state.profiles.forEach { profile ->
                    OsChip(
                        text = profile.name,
                        enabled = enabled,
                        onClick = { queueSend(profile.destinationId) },
                    )
                }
            }
        }
        if (state.targets.isNotEmpty()) {
            SheetLabel(text = stringResource(R.string.os_feature_sendto_impl_send_to))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
            ) {
                state.targets.forEach { target ->
                    OsSecondaryButton(
                        text = target.info.label(context),
                        icon = target.info.icon,
                        enabled = enabled,
                        onClick = {
                            when (target) {
                                is SendTarget.Upload -> queueSend(target.info.id)

                                is SendTarget.Hand -> scope.launch {
                                    val artifact = buildArtifact() ?: return@launch
                                    val uris: List<Uri> = ShareIntents.filesOf(artifact)
                                        .map { ShareIntents.uriFor(context, File(it)) }
                                    val intent = target.info.intent(
                                        context,
                                        MessageContext(
                                            document = document,
                                            pageCount = pageCount,
                                            displayName = artifact.displayName,
                                            mimeType = artifact.mimeType,
                                            attachments = uris,
                                        ),
                                    )
                                    context.startActivity(intent)
                                    onHandedOff()
                                }
                            }
                        },
                    )
                }
            }
        }
        state.messageKey?.let { key ->
            Text(
                text = stringResource(messageFor(key)),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = OsSpacing.xs),
            )
        }
    }
}

/** The line under the row for a send's outcome. The keys are [SendTargetsViewModel]'s. */
private fun messageFor(key: String): Int = when (key) {
    SendTargetsViewModel.MESSAGE_QUEUED -> R.string.os_feature_sendto_impl_send_queued
    SendTargetsViewModel.MESSAGE_ALREADY_SENT -> R.string.os_feature_sendto_impl_send_already_sent
    SendTargetsViewModel.MESSAGE_NO_DOCUMENT -> R.string.os_feature_sendto_impl_export_failed
    else -> R.string.os_feature_sendto_impl_send_no_destination
}
