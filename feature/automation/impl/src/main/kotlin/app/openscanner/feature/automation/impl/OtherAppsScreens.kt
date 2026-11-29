// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.UndoHost
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.rules.OtherAppsTrigger
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.AutomationOtherAppsAdvancedRoute
import app.openscanner.core.navigation.AutomationOtherAppsRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.ui.AdvancedOptionRow
import app.openscanner.core.ui.AdvancedRow
import app.openscanner.core.ui.AdvancedScreen
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.osViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/*
 * "When another app asks" (Milestone R, R.7, A2; M7 7.5, FR-WFL-004): the automation API is one of the automation triggers. Its
 * switch is on the Automations list; this screen holds the rest: the apps told of events, the key with Copy key and Make a new key
 * (the old key goes to Trash, with Undo), and Advanced, where the technical names, the output folder and the recognised-text choice
 * live (the W2 convention). The receivers, the guard and the key are unchanged, so every documented command keeps working.
 */

/** The trigger as the Automations list reads it: the Automation switch. */
@ContributesBinding(AppScope::class, binding = binding<OtherAppsTrigger>())
@SingleIn(AppScope::class)
@Inject
class AutomationApiTrigger(private val service: AutomationService) : OtherAppsTrigger {
    override val enabled: Flow<Boolean> get() = service.settingsFlow.map { it.enabled }

    override suspend fun setEnabled(on: Boolean) {
        service.setEnabled(on)
    }
}

/** The "another app asks" screens: the trigger, and its Advanced page. */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class OtherAppsEntries(private val navigator: AppNavigator) : EntryInstaller {
    override val order: Int = 216

    override fun EntryProviderScope<NavKey>.install() {
        entry<AutomationOtherAppsRoute> {
            OtherAppsDestination(
                onBack = { navigator.back() },
                onAdvanced = { navigator.goTo(AutomationOtherAppsAdvancedRoute) },
            )
        }
        entry<AutomationOtherAppsAdvancedRoute> {
            OtherAppsAdvancedDestination(onBack = { navigator.back() })
        }
    }
}

@Composable
private fun OtherAppsDestination(onBack: () -> Unit, onAdvanced: () -> Unit) {
    val viewModel = osViewModel<AutomationSettingsViewModel>(key = "automation_settings")
    val state by viewModel.state.collectAsStateWithLifecycle()
    val replaced by viewModel.replacedKey.collectAsStateWithLifecycle()
    val undoHost = LocalUndoHost.current
    val inTrash = stringResource(R.string.os_feature_automation_impl_key_in_trash)
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    // The old key goes to Trash, not away (Y2): Undo makes it the key again, and the new one takes its place in Trash.
    LaunchedEffect(replaced) {
        val item = replaced ?: return@LaunchedEffect
        undoHost?.showUndo(inTrash, undoLabel) { viewModel.undoNewKey(item) }
        viewModel.undoOffered()
    }
    ChangeFailures(viewModel, undoHost)
    OtherAppsContent(
        state = state,
        onAction = viewModel::onAction,
        keyForCopy = viewModel::keyForCopy,
        onBack = onBack,
        onAdvanced = onAdvanced,
    )
}

/** Says, once per failed change, that the change was not saved (the settings view model reports each one). */
@Composable
private fun ChangeFailures(viewModel: AutomationSettingsViewModel, undoHost: UndoHost?) {
    val failed = stringResource(R.string.os_feature_automation_impl_change_failed)
    LaunchedEffect(viewModel) {
        viewModel.failures.collect { undoHost?.show(failed) }
    }
}

/** The trigger's screen as a function of its state, so every row can be photographed without a ViewModel. */
@Composable
internal fun OtherAppsContent(
    state: AutomationSettingsUiState,
    onAction: (AutomationSettingsAction) -> Unit,
    keyForCopy: suspend () -> String,
    onBack: () -> Unit,
    onAdvanced: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val undoHost = LocalUndoHost.current
    val copyFailed = stringResource(R.string.os_feature_automation_impl_key_copy_failed)
    var keyCopied by remember { mutableStateOf(false) }
    val advancedInside = listOf(
        stringResource(R.string.os_feature_automation_impl_advanced_names),
        stringResource(R.string.os_feature_automation_impl_advanced_folder),
        stringResource(R.string.os_feature_automation_impl_advanced_text),
    )
    OsScreen(
        title = stringResource(R.string.os_feature_automation_impl_other_apps_title),
        subtitle = stringResource(R.string.os_feature_automation_impl_section_subtitle),
        onBack = onBack,
        titleStyle = MaterialTheme.typography.headlineSmall,
        modifier = modifier.fillMaxSize(),
    ) { inner ->
        Column(inner.fillMaxSize().verticalScroll(rememberScrollState())) {
            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_automation_impl_when_title)) {
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_automation_impl_switch_title),
                    // What the switch's position means now, so the row never says "Off" while it is on.
                    subtitle = stringResource(
                        if (state.enabled) {
                            R.string.os_feature_automation_impl_switch_subtitle_on
                        } else {
                            R.string.os_feature_automation_impl_switch_subtitle
                        },
                    ),
                    checked = state.enabled,
                    onCheckedChange = { onAction(AutomationSettingsAction.SetEnabled(it)) },
                )
            }

            OsSettingsSectionFrame(
                title = stringResource(R.string.os_feature_automation_impl_events_title),
                subtitle = stringResource(R.string.os_feature_automation_impl_events_subtitle),
            ) {
                if (state.installed.isEmpty()) {
                    Text(
                        text = stringResource(R.string.os_feature_automation_impl_events_none),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
                state.installed.forEachIndexed { index, packageName ->
                    if (index > 0) OsDivider()
                    OsSwitchRow(
                        title = stringResource(appLabelRes(packageName)),
                        checked = packageName in state.eventPackages,
                        onCheckedChange = { onAction(AutomationSettingsAction.SetEventPackage(packageName, it)) },
                    )
                }
            }

            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_automation_impl_key_title)) {
                Column(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                    Text(
                        text = stringResource(R.string.os_feature_automation_impl_key_subtitle),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OsSecondaryButton(
                            text = stringResource(R.string.os_feature_automation_impl_key_copy),
                            icon = OsIcons.Copy,
                            onClick = {
                                scope.launch {
                                    // A key that cannot be read or copied says so; before this the tap did nothing at all.
                                    val key = runCatching { keyForCopy() }.getOrNull()
                                    val copied = key != null &&
                                        copyKey(
                                            context,
                                            label = resources.getString(R.string.os_feature_automation_impl_key_title),
                                            key = key,
                                        )
                                    if (copied) keyCopied = true else undoHost?.show(copyFailed)
                                }
                            },
                        )
                        OsTextButton(
                            text = stringResource(R.string.os_feature_automation_impl_key_regenerate),
                            onClick = {
                                // The key just made has not been copied yet, so the note stops saying that it was.
                                keyCopied = false
                                onAction(AutomationSettingsAction.RegenerateKey)
                            },
                        )
                    }
                    Text(
                        text = stringResource(
                            if (keyCopied) {
                                R.string.os_feature_automation_impl_key_copied
                            } else {
                                R.string.os_feature_automation_impl_key_regenerate_note
                            },
                        ),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }

            // The Advanced row is its own heading and card (AdvancedRow titles itself "Advanced"), so no section heading sits above it.
            AdvancedRow(
                inside = advancedInside,
                onClick = onAdvanced,
                modifier = Modifier.padding(horizontal = 18.dp),
            )
        }
    }
}

@Composable
private fun OtherAppsAdvancedDestination(onBack: () -> Unit) {
    val viewModel = osViewModel<AutomationSettingsViewModel>(key = "automation_settings")
    val state by viewModel.state.collectAsStateWithLifecycle()
    ChangeFailures(viewModel, LocalUndoHost.current)
    OtherAppsAdvancedContent(state = state, onAction = viewModel::onAction, onBack = onBack)
}

/**
 * The trigger's Advanced page (W2): the names an automation app types (the key's extra and the four commands), the output folder,
 * and whether events and search results carry recognised text. The names are the app's contract, shown as they are, never
 * translated; the words around them are this module's strings.
 */
@Composable
internal fun OtherAppsAdvancedContent(
    state: AutomationSettingsUiState,
    onAction: (AutomationSettingsAction) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val undoHost = LocalUndoHost.current
    val notSaved = stringResource(R.string.os_feature_automation_impl_change_failed)
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            // The grant is kept across restarts, so a later automation can still write to the folder. A folder whose grant cannot be kept
            // is not saved: exports would silently stop working after a restart.
            val kept = runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }.isSuccess
            if (kept) {
                // A folder being replaced gives back its grant once the new one is kept, so the old folder is not left half-set.
                if (state.outputFolder != uri.toString()) releaseFolderGrant(context, state.outputFolder)
                onAction(AutomationSettingsAction.SetOutputFolder(uri.toString()))
            } else {
                undoHost?.show(notSaved)
            }
        }
    }
    AdvancedScreen(onBack = onBack, intro = stringResource(R.string.os_feature_automation_impl_advanced_intro)) {
        AdvancedOptionRow(
            name = stringResource(R.string.os_feature_automation_impl_extra_name),
            term = AutomationContract.EXTRA_KEY,
            description = stringResource(R.string.os_feature_automation_impl_extra_description),
        )
        OsDivider()
        AdvancedOptionRow(
            name = stringResource(R.string.os_feature_automation_impl_commands_name),
            description = listOf(
                AutomationContract.ACTION_SCAN,
                AutomationContract.ACTION_EXPORT,
                AutomationContract.ACTION_UPLOAD,
                AutomationContract.ACTION_QUERY,
            ).joinToString("\n"),
        )
        OsDivider()
        AdvancedOptionRow(
            name = stringResource(R.string.os_feature_automation_impl_folder_title),
            description = stringResource(
                if (state.outputFolder ==
                    null
                )
                    R.string.os_feature_automation_impl_folder_none
                else
                    R.string.os_feature_automation_impl_folder_set,
            ),
            onClick = { folderPicker.launch(null) },
        )
        if (state.outputFolder != null) {
            OsTextButton(
                text = stringResource(R.string.os_feature_automation_impl_folder_clear),
                onClick = {
                    releaseFolderGrant(context, state.outputFolder)
                    onAction(AutomationSettingsAction.SetOutputFolder(null))
                },
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        OsDivider()
        OsSwitchRow(
            title = stringResource(R.string.os_feature_automation_impl_text_title),
            subtitle = stringResource(R.string.os_feature_automation_impl_text_subtitle),
            checked = state.includeText,
            onCheckedChange = { onAction(AutomationSettingsAction.SetIncludeText(it)) },
        )
    }
}

/** The name of a known automation app, for the events list. */
private fun appLabelRes(packageName: String): Int = when (packageName) {
    KnownAutomationApps.TASKER -> R.string.os_feature_automation_impl_app_tasker
    KnownAutomationApps.MACRODROID -> R.string.os_feature_automation_impl_app_macrodroid
    else -> R.string.os_feature_automation_impl_app_automate
}

/**
 * Gives back the read and write grant a folder was kept with, once the person has cleared it or chosen another. Without this
 * the app would keep write access to a folder it no longer uses.
 */
private fun releaseFolderGrant(context: Context, folder: String?) {
    if (folder == null) return
    runCatching {
        context.contentResolver.releasePersistableUriPermission(
            folder.toUri(),
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
    }
}

/**
 * Copies the key to the clipboard, marked sensitive where the system can hide it from a preview. False when there is no clipboard
 * or the system refuses the copy, so the screen can say so.
 */
private fun copyKey(context: Context, label: String, key: String): Boolean = runCatching {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return@runCatching false
    val clip = ClipData.newPlainText(label, key)
    clip.description.extras = PersistableBundle().apply {
        putBoolean(SENSITIVE_EXTRA, true)
    }
    clipboard.setPrimaryClip(clip)
    true
}.getOrDefault(false)

/** The clipboard flag that asks the system not to show the content in a preview (API 33 and later; older systems ignore it). */
private const val SENSITIVE_EXTRA = "android.content.extra.IS_SENSITIVE"
