// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.common.CrashReporter
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The saved crash report, to read before anything is sent (M1 1.25-03, FR-SEC-012, NFR-PRIV-003).
 *
 * It opens on the next launch after a crash the person had allowed a report for, and shows the whole file - the exception classes,
 * the frames, the versions and the last events, with no message text, title or path - so that **Share** is a choice made with the
 * contents in front of them. It sends nothing itself: Share is the system's own share sheet, and there is no address in this
 * app to send a report to. **Delete** removes it.
 */
@Composable
fun CrashReportScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val undoHost = LocalUndoHost.current
    val shareFailed = stringResource(R.string.os_feature_settings_impl_share_failed)
    val reporter =
        remember { CrashReporter(CrashReporter.directoryOf(context), consent = { true }, describe = { emptyList() }) }
    var file by remember { mutableStateOf<File?>(null) }
    var text by remember { mutableStateOf<String?>(null) }
    // False until the read has finished: "No crash report" is only said once the answer is known, not while it is on its way.
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val newest = reporter.reports().lastOrNull()
        file = newest
        text = newest?.let { withContext(Dispatchers.IO) { runCatching { it.readText() }.getOrNull() } }
        loaded = true
        // Seeing it counts as being offered it: it is not put in front of the person again at the next launch.
        newest?.let(reporter::markOffered)
    }
    CrashReportContent(
        text = text,
        loaded = loaded,
        onBack = onBack,
        onShare = {
            val report = text
            if (report != null && !shareText(context, report, name = "openscanner-crash-report.txt")) {
                undoHost?.show(shareFailed)
            }
        },
        onDelete = {
            file?.let(reporter::delete)
            onBack()
        },
        modifier = modifier,
    )
}

@Composable
internal fun CrashReportContent(
    text: String?,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    /** False while the report is being read: the screen shows nothing rather than "No crash report" for that moment. */
    loaded: Boolean = true,
) {
    // A crash report stays out of Trash on purpose (D5): it should not linger. Deleting it asks first, and names it.
    var confirmingDelete by remember { mutableStateOf(false) }
    if (confirmingDelete) {
        ConfirmSheet(
            title = stringResource(R.string.os_feature_settings_impl_crash_delete_title),
            consequence = stringResource(R.string.os_feature_settings_impl_crash_delete_body),
            confirmLabel = stringResource(R.string.os_feature_settings_impl_crash_delete),
            onConfirm = {
                confirmingDelete = false
                onDelete()
            },
            onDismiss = { confirmingDelete = false },
        )
    }
    OsScreen(
        // Pads its own bottom (see its navigationBarsPadding), so the frame does not add the bar again.
        padNavigationBar = false,
        title = stringResource(R.string.os_feature_settings_impl_crash_title),
        subtitle = stringResource(R.string.os_feature_settings_impl_crash_subtitle),
        modifier = modifier,
        onBack = onBack,
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            if (!loaded) {
                // Still reading: nothing yet.
            } else if (text == null) {
                OsEmptyState(
                    title = stringResource(R.string.os_feature_settings_impl_crash_none_title),
                    message = stringResource(R.string.os_feature_settings_impl_crash_none_message),
                )
            } else {
                Text(
                    text = text,
                    color = OsTheme.colors.ink,
                    style = AppType.mono,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_settings_impl_crash_share),
                        onClick = onShare,
                        modifier = Modifier.weight(1f),
                    )
                    OsSecondaryButton(
                        text = stringResource(R.string.os_feature_settings_impl_crash_delete),
                        onClick = { confirmingDelete = true },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
