// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.impl.R
import kotlinx.coroutines.launch

/**
 * Settings → Destinations (FR-SND-003, FR-SND-005, FR-SND-006, FR-SND-007).
 *
 * Four groups, each a decision the person makes once: where finished documents go and whether they go by themselves (auto-export
 * and inbox mode, with the folder and the format); the accounts cloud destinations use, and when they may use the network; the
 * email defaults; and the Sending list. Changes save as they are made.
 *
 * Turning auto-export on sends only documents finished from then on. The library the person already has is not sent.
 */
class DestinationsSection : SettingsSection {
    override val id: String = "destinations"

    /** After Text recognition (150) and before Privacy (210): where a document goes is closer to what it is than to who may see it. */
    override val order: Int = 180

    override val searchKeywords: List<String> = listOf(
        "send", "destination", "folder", "auto export", "auto-export", "inbox", "email", "mail", "drive", "cloud",
        "sending", "queue", "upload", "wifi", "charging", "profile", "password", "subfolder", "naming",
    )

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_sendto_impl_settings_title)

    @Composable
    override fun subtitle(): String = stringResource(R.string.os_feature_sendto_impl_settings_subtitle)

    @Composable
    override fun Content(modifier: Modifier) {
        val viewModel = osViewModel<DestinationsSettingsViewModel>(key = "destinations")
        val state by viewModel.state.collectAsStateWithLifecycle()
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val settings = state.settings

        val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
            if (folder != null) {
                // The grant outlives the screen only if it is persisted; a failure here means the folder works until the app restarts.
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        folder,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
                viewModel.setFolder(folder.toString())
            }
        }

        // A sign-in the browser finished is completed when the person is back here, and only then.
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResume() }

        Column(modifier.fillMaxWidth()) {
            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_sendto_impl_auto_title)) {
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_sendto_impl_auto_export_title),
                    subtitle = stringResource(R.string.os_feature_sendto_impl_auto_export_subtitle),
                    checked = settings.autoExport,
                    onCheckedChange = { viewModel.setAutoExport(it) },
                    enabled = settings.defaultFolderUri != null,
                )
                OsListRow(
                    title = stringResource(R.string.os_feature_sendto_impl_folder_title),
                    subtitle = stringResource(
                        if (settings.defaultFolderUri == null) {
                            R.string.os_feature_sendto_impl_folder_none
                        } else {
                            R.string.os_feature_sendto_impl_folder_chosen
                        },
                    ),
                    onClick = { folderPicker.launch(null) },
                )
                if (settings.autoExport) {
                    OsSwitchRow(
                        title = stringResource(R.string.os_feature_sendto_impl_inbox_title),
                        subtitle = stringResource(R.string.os_feature_sendto_impl_inbox_subtitle),
                        checked = settings.inboxMode,
                        onCheckedChange = { viewModel.setInboxMode(it) },
                    )
                }
                Text(
                    text = stringResource(R.string.os_feature_sendto_impl_format_label),
                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.inkMuted,
                    // Inset like the list rows above it (16 dp), so the label and chips line up with their titles.
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = OsSpacing.xs),
                )
                FlowRow(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = OsSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
                ) {
                    state.formats.forEach { format ->
                        OsChip(
                            text = format.id.uppercase(),
                            selected = settings.sendFormat == format.id,
                            onClick = { viewModel.setSendFormat(format) },
                        )
                    }
                }
            }

            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_sendto_impl_accounts_title)) {
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_sendto_impl_wifi_title),
                    subtitle = stringResource(R.string.os_feature_sendto_impl_wifi_subtitle),
                    checked = settings.wifiOnly,
                    onCheckedChange = { viewModel.setWifiOnly(it) },
                )
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_sendto_impl_charging_title),
                    subtitle = stringResource(R.string.os_feature_sendto_impl_charging_subtitle),
                    checked = settings.chargingOnly,
                    onCheckedChange = { viewModel.setChargingOnly(it) },
                )
                state.accounts.forEach { destination ->
                    AccountRow(
                        destination = destination,
                        connection = state.connections[destination.id],
                        problem = state.connectProblems[destination.id],
                        onConnect = {
                            scope.launch {
                                val intent = viewModel.connect(context, destination.id)
                                if (intent != null) context.startActivity(intent)
                            }
                        },
                        onDisconnect = { viewModel.disconnect(destination.id) },
                        onChoose = if (viewModel.chooseRoute(destination.id) != null) {
                            { viewModel.openChoose(destination.id) }
                        } else {
                            null
                        },
                    )
                }
            }

            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_sendto_impl_email_title)) {
                FieldRow(
                    label = stringResource(R.string.os_feature_sendto_impl_email_recipient),
                    value = settings.emailRecipient,
                    onChange = { viewModel.setEmailRecipient(it) },
                )
                FieldRow(
                    label = stringResource(R.string.os_feature_sendto_impl_email_self),
                    value = settings.emailSelfAddress,
                    onChange = { viewModel.setEmailSelfAddress(it) },
                )
                FieldRow(
                    label = stringResource(R.string.os_feature_sendto_impl_email_subject),
                    value = settings.emailSubject,
                    onChange = { viewModel.setEmailSubject(it) },
                )
                FieldRow(
                    label = stringResource(R.string.os_feature_sendto_impl_email_body),
                    value = settings.emailBody,
                    onChange = { viewModel.setEmailBody(it) },
                )
                Text(
                    text = stringResource(R.string.os_feature_sendto_impl_email_tokens),
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(top = OsSpacing.xxs),
                )
            }

            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_sendto_impl_profiles_title)) {
                if (state.profiles.isEmpty()) {
                    Text(
                        text = stringResource(R.string.os_feature_sendto_impl_profiles_empty),
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = OsTheme.colors.inkMuted,
                    )
                }
                state.profiles.forEach { profile ->
                    val destination = state.destinations.firstOrNull { it.id == profile.destinationId }
                        ?.label(context)
                        ?: profile.destinationId
                    OsListRow(
                        title = profile.name,
                        subtitle = stringResource(
                            R.string.os_feature_sendto_impl_profile_summary,
                            destination,
                            profile.format.uppercase(),
                        ),
                        onClick = { viewModel.openProfile(profile.id) },
                    )
                }
                OsListRow(
                    title = stringResource(R.string.os_feature_sendto_impl_profile_add),
                    leading = OsIcons.Add,
                    onClick = { viewModel.openProfile(null) },
                )
            }

            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_sendto_impl_sending_title)) {
                OsListRow(
                    title = stringResource(R.string.os_feature_sendto_impl_sending_open),
                    subtitle = stringResource(R.string.os_feature_sendto_impl_sending_count, state.pending),
                    onClick = { viewModel.openSending() },
                )
            }
        }
    }
}

@Composable
private fun AccountRow(
    destination: UploadDestination,
    connection: DestinationConnection?,
    /** Why the last attempt to connect was refused, as a string resource, or null. Shown in place of "Not connected". */
    problem: Int?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    /** Opens what the destination sends to (a SharePoint library, a OneNote section), or null when it has nothing to choose. */
    onChoose: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val connected = connection is DestinationConnection.Connected
    OsListRow(
        title = destination.label(context),
        subtitle = stringResource(if (!connected && problem != null) problem else connectionLabel(connection)),
        trailing = {
            if (connected) {
                Row(horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs)) {
                    if (onChoose != null) OsTextButton(text = stringResource(R.string.os_feature_sendto_impl_choose), onClick = onChoose)
                    OsTextButton(text = stringResource(R.string.os_feature_sendto_impl_disconnect), onClick = onDisconnect)
                }
            } else {
                OsTextButton(text = stringResource(R.string.os_feature_sendto_impl_connect), onClick = onConnect)
            }
        },
    )
}

private fun connectionLabel(connection: DestinationConnection?): Int = when (connection) {
    is DestinationConnection.Connected -> R.string.os_feature_sendto_impl_connection_connected
    DestinationConnection.SignInAgain -> R.string.os_feature_sendto_impl_connection_again
    DestinationConnection.NotConnected, null -> R.string.os_feature_sendto_impl_connection_none
    DestinationConnection.NoAccount -> R.string.os_feature_sendto_impl_connection_none
}

@Composable
private fun FieldRow(label: String, value: String, onChange: (String) -> Unit) {
    OsTextField(
        value = value,
        onValueChange = onChange,
        label = label,
        singleLine = true,
        modifier = Modifier.padding(vertical = OsSpacing.xxs),
    )
}
