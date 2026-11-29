// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.TemplateTokenChips
import app.openscanner.core.ui.TemplateTokenChoice
import app.openscanner.core.ui.TemplateTokenField
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.settingsRowHighlight
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.RecentShareControl
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.impl.R
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Settings → Destinations (FR-SND-003, FR-SND-005, FR-SND-006, FR-SND-007).
 *
 * The Sending room's destinations: where finished documents go and whether they go by themselves (auto-export and "Move to a
 * folder after sending", with the folder and the format); the accounts cloud destinations use; the email defaults; and the Sending
 * list. The network choice (Wi-Fi only, only while charging) is one row here that leads to the Network page, where the cloud sends
 * slice draws its switches (R.13b). Automation apps is an expert row, on the room's Advanced page.
 *
 * Turning auto-export on sends only documents finished from then on. The library the person already has is not sent.
 *
 * [onOpenNetwork] opens the Network page; [onOpenAutomationApps] opens the automation apps page. Both come from the shell.
 */
class DestinationsSection(
    /** Opens the Network page, where the Wi-Fi and charging limits on cloud sends are set. */
    private val onOpenNetwork: () -> Unit = {},
    /** Opens the automation apps page, from the Advanced row. */
    private val onOpenAutomationApps: () -> Unit = {},
) : SettingsSection {
    override val id: String = "destinations"

    /** After Text recognition (150) and before Privacy (210): where a document goes is closer to what it is than to who may see it. */
    override val order: Int = 180

    override val searchKeywords: List<String> = listOf(
        "send", "destination", "folder", "auto export", "auto-export", "inbox", "email", "mail", "drive", "cloud",
        "sending", "queue", "upload", "wifi", "charging", "profile", "password", "subfolder", "naming",
    )

    /** The Sending and backup room (R.13): where copies go, and the Wi-Fi and charging limits on sends. */
    override val group: SettingsGroup = SettingsGroup.SENDING

    @Composable
    override fun entries(): List<SettingEntry> = listOf(
        SettingEntry(
            id = "sending.auto_export",
            title = stringResource(R.string.os_feature_sendto_impl_auto_export_title),
            keywords = listOf("export", "finished", "automatic", "auto", "folder"),
        ),
        SettingEntry(
            id = "sending.folder",
            title = stringResource(R.string.os_feature_sendto_impl_folder_title),
            kind = SettingKind.CHOICE,
            keywords = listOf("folder", "save", "directory", "phone"),
        ),
        SettingEntry(
            id = "sending.inbox_mode",
            title = stringResource(R.string.os_feature_sendto_impl_inbox_title),
            keywords = listOf("trash", "delete", "original", "after export", "move", "inbox"),
        ),
        SettingEntry(
            id = "sendto.network",
            title = stringResource(R.string.os_feature_sendto_impl_network_row),
            kind = SettingKind.LINK,
            keywords = listOf("wifi", "wi-fi", "wireless", "network", "mobile data", "cellular", "charging", "battery", "plugged", "power"),
        ),
        SettingEntry(
            id = "sending.email_recipient",
            title = stringResource(R.string.os_feature_sendto_impl_email_recipient),
            kind = SettingKind.CHOICE,
            keywords = listOf("email", "mail", "recipient", "send to"),
        ),
        SettingEntry(
            id = "sending.email_subject",
            title = stringResource(R.string.os_feature_sendto_impl_email_subject),
            kind = SettingKind.CHOICE,
            keywords = listOf("email", "subject", "title", "mail"),
        ),
        SettingEntry(
            id = "sending.profiles",
            title = stringResource(R.string.os_feature_sendto_impl_profiles_title),
            kind = SettingKind.CHOICE,
            keywords = listOf("profile", "password", "pdf password", "subfolder", "naming"),
        ),
        SettingEntry(
            id = "sending.sending_list",
            title = stringResource(R.string.os_feature_sendto_impl_sending_open),
            kind = SettingKind.LINK,
            keywords = listOf("queue", "sending", "upload", "failed", "waiting"),
        ),
        SettingEntry(
            id = "sendto.automation_apps",
            title = stringResource(R.string.os_feature_sendto_impl_automation_apps_title),
            kind = SettingKind.LINK,
            keywords = listOf("automation", "tasker", "macrodroid", "automate", "scan", "share", "intent"),
            advanced = true,
        ),
    )

    /** How many copies are on their way, from the same store the Sending list reads. */
    @Composable
    override fun summary(): String? {
        val viewModel = osViewModel<DestinationsSettingsViewModel>(key = "destinations")
        val state by viewModel.state.collectAsStateWithLifecycle()
        return if (state.pending > 0) {
            stringResource(R.string.os_feature_sendto_impl_sending_count, state.pending)
        } else {
            stringResource(R.string.os_feature_sendto_impl_summary_nothing_waiting)
        }
    }

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_sendto_impl_settings_title)

    @Composable
    override fun subtitle(): String = stringResource(R.string.os_feature_sendto_impl_settings_subtitle)

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        val viewModel = osViewModel<DestinationsSettingsViewModel>(key = "destinations")
        val state by viewModel.state.collectAsStateWithLifecycle()
        val recent = osViewModel<RecentAppsSettingsViewModel>(key = "recent-apps")
        val context = LocalContext.current
        val resources = LocalResources.current
        val scope = rememberCoroutineScope()
        val settings = state.settings
        val undoHost = LocalUndoHost.current
        // A folder sheet that is open when the screen rotates stays open: the choice is kept like the other sheets' (rotation test).
        var choosingInboxFolder by rememberSaveable { mutableStateOf(false) }
        val emailTokens = emailTokenChoices()
        // The email fields hold what the person types here and write it to the settings after a short pause, so a slow write cannot
        // put back the characters typed after it started.
        val emailRecipient = rememberTypedText(settings.emailRecipient) { viewModel.setEmailRecipient(it) }
        val emailSelf = rememberTypedText(settings.emailSelfAddress) { viewModel.setEmailSelfAddress(it) }
        val emailSubject = rememberTypedText(settings.emailSubject) { viewModel.setEmailSubject(it) }
        val emailBody = rememberTypedText(settings.emailBody) { viewModel.setEmailBody(it) }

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
                    modifier = Modifier.settingsRowHighlight("sending.auto_export", highlightEntryId),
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
                    onClick = { folderPicker.launch(FolderPickerStart.uri) },
                    modifier = Modifier.settingsRowHighlight("sending.folder", highlightEntryId),
                )
                if (settings.autoExport) {
                    OsSwitchRow(
                        title = stringResource(R.string.os_feature_sendto_impl_inbox_title),
                        subtitle = stringResource(R.string.os_feature_sendto_impl_inbox_subtitle),
                        checked = settings.inboxMode,
                        onCheckedChange = { viewModel.setInboxMode(it) },
                        modifier = Modifier.settingsRowHighlight("sending.inbox_mode", highlightEntryId),
                    )
                    if (settings.inboxMode) {
                        // Where a sent document goes: a library folder, "Sent" until the person picks another. Never Trash.
                        val chosen = state.libraryFolders.firstOrNull { it.id.value == settings.inboxFolderId }
                        OsListRow(
                            title = stringResource(R.string.os_feature_sendto_impl_inbox_folder_title),
                            subtitle = chosen?.name ?: stringResource(R.string.os_feature_sendto_impl_inbox_folder_default),
                            onClick = { choosingInboxFolder = true },
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.os_feature_sendto_impl_format_label),
                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.inkMuted,
                    // The card's frame insets it like the list rows above, so the label and chips line up with their titles (A13b-040).
                    modifier = Modifier.padding(top = OsSpacing.xs),
                )
                FlowRow(
                    modifier = Modifier.padding(bottom = OsSpacing.sm),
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
                // The Wi-Fi and charging limits are drawn on the Network page; this row states them and leads there.
                OsListRow(
                    title = stringResource(R.string.os_feature_sendto_impl_network_row),
                    subtitle = stringResource(networkLabel(settings)),
                    onClick = onOpenNetwork,
                    modifier = Modifier.settingsRowHighlight("sendto.network", highlightEntryId),
                )
                state.accounts.forEach { destination ->
                    AccountRow(
                        destination = destination,
                        connection = state.connections[destination.id],
                        problem = state.connectProblems[destination.id],
                        onConnect = {
                            scope.launch {
                                val intent = viewModel.connect(context, destination.id)
                                if (intent == null) {
                                    // The consent the sign-in needs was not saved: the switch stays where it was, and the person is told.
                                    if (viewModel.state.value.consentNotSaved) {
                                        undoHost?.show(resources.getString(R.string.os_feature_sendto_impl_consent_not_saved))
                                    }
                                    return@launch
                                }
                                // A phone with no browser has nothing to finish the sign-in in: the person is told, and nothing crashes.
                                try {
                                    context.startActivity(intent)
                                } catch (noBrowser: ActivityNotFoundException) {
                                    undoHost?.show(resources.getString(R.string.os_feature_sendto_impl_connect_no_browser))
                                }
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
                    value = emailRecipient.value,
                    onChange = { emailRecipient.value = it },
                    modifier = Modifier.settingsRowHighlight("sending.email_recipient", highlightEntryId),
                )
                FieldRow(
                    label = stringResource(R.string.os_feature_sendto_impl_email_self),
                    value = emailSelf.value,
                    onChange = { emailSelf.value = it },
                )
                // The subject and the body keep the stored template; a chip tap appends its token to that text.
                TemplateTokenField(
                    value = emailSubject.value,
                    onValueChange = { emailSubject.value = it },
                    label = stringResource(R.string.os_feature_sendto_impl_email_subject),
                    choices = emailTokens,
                    modifier = Modifier
                        .settingsRowHighlight("sending.email_subject", highlightEntryId)
                        .padding(vertical = OsSpacing.xxs),
                )
                TemplateTokenChips(
                    choices = emailTokens,
                    // Appends inside the stored value, so two chips tapped quickly both land.
                    onInsert = { viewModel.appendEmailSubject(it) },
                    modifier = Modifier.padding(vertical = OsSpacing.xs),
                )
                TemplateTokenField(
                    value = emailBody.value,
                    onValueChange = { emailBody.value = it },
                    label = stringResource(R.string.os_feature_sendto_impl_email_body),
                    choices = emailTokens,
                    modifier = Modifier.padding(vertical = OsSpacing.xxs),
                )
                TemplateTokenChips(
                    choices = emailTokens,
                    onInsert = { viewModel.appendEmailBody(it) },
                    modifier = Modifier.padding(vertical = OsSpacing.xs),
                )
            }

            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_sendto_impl_profiles_title)) {
                if (state.profiles.isEmpty()) {
                    Text(
                        text = stringResource(R.string.os_feature_sendto_impl_profiles_empty),
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = OsTheme.colors.inkMuted,
                        modifier = Modifier.padding(vertical = OsSpacing.xs),
                    )
                }
                state.profiles.forEach { profile ->
                    // A destination this build or the policy does not offer is said so: its raw id means nothing to the person.
                    val destination = state.destinations.firstOrNull { it.id == profile.destinationId }?.label(context)
                    OsListRow(
                        title = profile.name,
                        subtitle = destination?.let {
                            stringResource(R.string.os_feature_sendto_impl_profile_summary, it, profile.format.uppercase())
                        } ?: stringResource(R.string.os_feature_sendto_impl_profile_unavailable_destination),
                        onClick = { viewModel.openProfile(profile.id) },
                    )
                }
                OsListRow(
                    title = stringResource(R.string.os_feature_sendto_impl_profile_add),
                    leading = OsIcons.Add,
                    onClick = { viewModel.openProfile(null) },
                    modifier = Modifier.settingsRowHighlight("sending.profiles", highlightEntryId),
                )
            }

            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_sendto_impl_sending_title)) {
                OsListRow(
                    title = stringResource(R.string.os_feature_sendto_impl_sending_open),
                    subtitle = stringResource(R.string.os_feature_sendto_impl_sending_count, state.pending),
                    onClick = { viewModel.openSending() },
                    modifier = Modifier.settingsRowHighlight("sending.sending_list", highlightEntryId),
                )
                OsListRow(
                    title = stringResource(R.string.os_feature_sendto_impl_clear_recent_title),
                    subtitle = stringResource(R.string.os_feature_sendto_impl_clear_recent_subtitle),
                    onClick = { recent.clearRecent() },
                )
            }
        }

        if (choosingInboxFolder) {
            OsBottomSheet(
                onDismiss = { choosingInboxFolder = false },
                title = stringResource(R.string.os_feature_sendto_impl_inbox_folder_title),
            ) {
                OsListRow(
                    title = stringResource(R.string.os_feature_sendto_impl_inbox_folder_default),
                    trailing = { if (settings.inboxFolderId == null) OsIcon(OsIcons.Check, contentDescription = null) },
                    onClick = {
                        viewModel.setInboxFolder(null)
                        choosingInboxFolder = false
                    },
                )
                state.libraryFolders.forEach { folder ->
                    OsListRow(
                        title = folder.name,
                        trailing = { if (settings.inboxFolderId == folder.id.value) OsIcon(OsIcons.Check, contentDescription = null) },
                        onClick = {
                            viewModel.setInboxFolder(folder.id.value)
                            choosingInboxFolder = false
                        },
                    )
                }
            }
        }
    }

    /** The expert rows (R.13b): automation apps, which lives on the room's Advanced page. */
    @Composable
    override fun AdvancedContent(modifier: Modifier, highlightEntryId: String?) {
        Column(modifier.fillMaxWidth()) {
            OsSettingsSectionFrame(title = title()) {
                OsListRow(
                    title = stringResource(R.string.os_feature_sendto_impl_automation_apps_title),
                    subtitle = stringResource(R.string.os_feature_sendto_impl_automation_apps_subtitle),
                    onClick = onOpenAutomationApps,
                    modifier = Modifier.settingsRowHighlight("sendto.automation_apps", highlightEntryId),
                )
            }
        }
    }
}

/**
 * Clears the app's own recent-share history (R.9): the one action the Sending block offers, since the history belongs to
 * [RecentShareControl]. It is kept beside the section, so the row needs no change to [DestinationsSettingsViewModel].
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class RecentAppsSettingsViewModel(
    private val recent: RecentShareControl,
) : ViewModel() {
    /** Forgets every recent app. Share lists none until the person shares again. */
    fun clearRecent() {
        viewModelScope.launchSafely("DestinationsSection.clearRecent") { recent.clear() }
    }
}

/** The email tokens an editor offers, in the order the naming template lists them, each with the label its chip shows. */
@Composable
private fun emailTokenChoices(): List<TemplateTokenChoice> = listOf(
    TemplateTokenChoice(name = "title", label = stringResource(R.string.os_feature_sendto_impl_token_title)),
    TemplateTokenChoice(name = "date", label = stringResource(R.string.os_feature_sendto_impl_token_date)),
    TemplateTokenChoice(name = "time", label = stringResource(R.string.os_feature_sendto_impl_token_time)),
    TemplateTokenChoice(name = "pages", label = stringResource(R.string.os_feature_sendto_impl_token_pages)),
    TemplateTokenChoice(name = "type", label = stringResource(R.string.os_feature_sendto_impl_token_type)),
    TemplateTokenChoice(name = "counter", label = stringResource(R.string.os_feature_sendto_impl_token_counter)),
)

/** The network choice in words, for the Network row: the state the Network page's switches set. */
private fun networkLabel(settings: SendToSettings): Int = when {
    settings.wifiOnly && settings.chargingOnly -> R.string.os_feature_sendto_impl_network_both
    settings.wifiOnly -> R.string.os_feature_sendto_impl_network_wifi
    settings.chargingOnly -> R.string.os_feature_sendto_impl_network_charging
    else -> R.string.os_feature_sendto_impl_network_any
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

/** How long the person must pause typing before the text is written to the settings. */
private const val TYPED_TEXT_PAUSE_MS = 400L

/**
 * Text the person types, held on this screen and written with [onWrite] once they pause. The stored value only moves the text when the
 * person has not typed since the last value they were shown, so a write that lands late cannot take back what they typed after it.
 */
@Composable
private fun rememberTypedText(stored: String, onWrite: (String) -> Unit): MutableState<String> {
    val text = remember { mutableStateOf(stored) }
    var shown by remember { mutableStateOf(stored) }
    val latestStored by rememberUpdatedState(stored)
    val latestWrite by rememberUpdatedState(onWrite)
    LaunchedEffect(stored) {
        if (text.value == shown) text.value = stored
        shown = stored
    }
    LaunchedEffect(text.value) {
        if (text.value != stored) {
            delay(TYPED_TEXT_PAUSE_MS)
            onWrite(text.value)
        }
    }
    // Leaving the screen within the pause cancels the write above, so the characters typed last are written here instead of lost.
    DisposableEffect(Unit) {
        onDispose {
            if (text.value != latestStored) latestWrite(text.value)
        }
    }
    return text
}

@Composable
private fun FieldRow(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    OsTextField(
        value = value,
        onValueChange = onChange,
        label = label,
        singleLine = true,
        modifier = modifier.padding(vertical = OsSpacing.xxs),
    )
}
