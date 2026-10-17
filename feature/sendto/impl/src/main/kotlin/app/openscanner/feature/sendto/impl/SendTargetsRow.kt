// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsSecondaryButton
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
    if (state.targets.isEmpty() || document == null) return

    Column(modifier.fillMaxWidth().padding(top = 12.dp)) {
        SheetLabel(text = stringResource(R.string.os_feature_sendto_impl_send_to))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            state.targets.forEach { target ->
                OsSecondaryButton(
                    text = target.info.label(context),
                    icon = target.info.icon,
                    enabled = enabled,
                    onClick = {
                        when (target) {
                            is SendTarget.Upload -> viewModel.send(documentId, target.info.id)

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
        state.messageKey?.let { key ->
            Text(
                text = stringResource(messageFor(key)),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp),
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
