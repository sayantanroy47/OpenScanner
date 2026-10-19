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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import kotlinx.coroutines.launch

/**
 * The "Automation" settings section (M7 7.5, FR-WFL-004, decision D10): the switch, the key, the apps that are told of events, the
 * recognised-text choice and the output folder.
 *
 * It sits after the privacy and lock sections, because it is the one place another app is let in.
 */
class AutomationSection : SettingsSection {
    override val id: String = "automation"

    /** After the app lock (220), with the other sections that let a change in from outside. */
    override val order: Int = 240

    override val searchKeywords: List<String> =
        listOf("automation", "Tasker", "MacroDroid", "Automate", "key", "intent", "broadcast", "export", "folder")

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_automation_impl_section_title)

    @Composable
    override fun subtitle(): String = stringResource(R.string.os_feature_automation_impl_section_subtitle)

    @Composable
    override fun Content(modifier: Modifier) {
        val viewModel = osViewModel<AutomationSettingsViewModel>(key = "automation_settings")
        val state by viewModel.state.collectAsStateWithLifecycle()
        AutomationSettingsContent(
            state = state,
            onAction = viewModel::onAction,
            keyForCopy = viewModel::keyForCopy,
            modifier = modifier,
        )
    }
}

/** The section as a function of its state, so every row can be photographed without a ViewModel. */
@Composable
internal fun AutomationSettingsContent(
    state: AutomationSettingsUiState,
    onAction: (AutomationSettingsAction) -> Unit,
    keyForCopy: suspend () -> String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var keyCopied by remember { mutableStateOf(false) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            // The grant is kept across restarts, so a later automation can still write to the folder.
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            onAction(AutomationSettingsAction.SetOutputFolder(uri.toString()))
        }
    }

    OsSettingsSectionFrame(
        title = stringResource(R.string.os_feature_automation_impl_section_title),
        art = PaperCutArt.LIBRARY,
        subtitle = stringResource(R.string.os_feature_automation_impl_section_subtitle),
        modifier = modifier,
    ) {
        OsSwitchRow(
            title = stringResource(R.string.os_feature_automation_impl_switch_title),
            // What the switch's position means now, so the row never says "Off" while it is on.
            subtitle = stringResource(
                if (state.enabled) R.string.os_feature_automation_impl_switch_subtitle_on else R.string.os_feature_automation_impl_switch_subtitle,
            ),
            checked = state.enabled,
            onCheckedChange = { onAction(AutomationSettingsAction.SetEnabled(it)) },
        )
        OsDivider()
        OsListRow(
            title = stringResource(R.string.os_feature_automation_impl_key_copy),
            subtitle = stringResource(R.string.os_feature_automation_impl_key_subtitle),
            onClick = {
                scope.launch {
                    val key = runCatching { keyForCopy() }.getOrNull() ?: return@launch
                    copyKey(context, label = context.getString(R.string.os_feature_automation_impl_key_title), key = key)
                    keyCopied = true
                }
            },
        )
        if (keyCopied) {
            Text(
                text = stringResource(R.string.os_feature_automation_impl_key_copied),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            )
        }
        OsDivider()
        OsListRow(
            title = stringResource(R.string.os_feature_automation_impl_key_regenerate),
            subtitle = stringResource(R.string.os_feature_automation_impl_key_regenerate_note),
            onClick = { onAction(AutomationSettingsAction.RegenerateKey) },
        )

        OsDivider()
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
            Text(
                text = stringResource(R.string.os_feature_automation_impl_events_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = stringResource(R.string.os_feature_automation_impl_events_subtitle),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (state.installed.isEmpty()) {
            Text(
                text = stringResource(R.string.os_feature_automation_impl_events_none),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
            )
        }
        state.installed.forEach { packageName ->
            OsSwitchRow(
                title = stringResource(appLabelRes(packageName)),
                checked = packageName in state.eventPackages,
                onCheckedChange = { onAction(AutomationSettingsAction.SetEventPackage(packageName, it)) },
            )
        }

        OsDivider()
        OsSwitchRow(
            title = stringResource(R.string.os_feature_automation_impl_text_title),
            subtitle = stringResource(R.string.os_feature_automation_impl_text_subtitle),
            checked = state.includeText,
            onCheckedChange = { onAction(AutomationSettingsAction.SetIncludeText(it)) },
        )

        OsDivider()
        OsListRow(
            title = stringResource(R.string.os_feature_automation_impl_folder_title),
            subtitle = stringResource(
                if (state.outputFolder == null) {
                    R.string.os_feature_automation_impl_folder_none
                } else {
                    R.string.os_feature_automation_impl_folder_set
                },
            ),
            onClick = { folderPicker.launch(null) },
        )
        if (state.outputFolder != null) {
            OsListRow(
                title = stringResource(R.string.os_feature_automation_impl_folder_clear),
                onClick = { onAction(AutomationSettingsAction.SetOutputFolder(null)) },
            )
        }
    }
}

/** The name of a known automation app, for the settings list. */
private fun appLabelRes(packageName: String): Int = when (packageName) {
    KnownAutomationApps.TASKER -> R.string.os_feature_automation_impl_app_tasker
    KnownAutomationApps.MACRODROID -> R.string.os_feature_automation_impl_app_macrodroid
    else -> R.string.os_feature_automation_impl_app_automate
}

/** Copies the key to the clipboard, marked sensitive where the system can hide it from a preview. */
private fun copyKey(context: Context, label: String, key: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    val clip = ClipData.newPlainText(label, key)
    clip.description.extras = PersistableBundle().apply {
        putBoolean(SENSITIVE_EXTRA, true)
    }
    clipboard.setPrimaryClip(clip)
}

/** The clipboard flag that asks the system not to show the content in a preview (API 33 and later; older systems ignore it). */
private const val SENSITIVE_EXTRA = "android.content.extra.IS_SENSITIVE"
