// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel
import app.openscanner.feature.camera.impl.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sheets and labels (Milestone R, R.13): the two sheets this app prints, moved out of the Scanning settings. The separator sheet goes
 * between two documents so a stack splits (see "Split at separator sheets"); the numbered labels are stuck on paper files, starting at
 * the next number the app would use. Each makes one PDF and shares it; a failure says so in its row.
 */
@Composable
fun SheetsAndLabelsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<ScanningViewModel>(key = "scanning")
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sheetFailed by remember { mutableStateOf(false) }
    var labelsFailed by remember { mutableStateOf(false) }
    var labelsBusy by remember { mutableStateOf(false) }
    OsScreen(
        title = stringResource(R.string.os_feature_camera_impl_sheets_title),
        modifier = modifier,
        onBack = onBack,
    ) { screenModifier ->
        Column(screenModifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text(
                text = stringResource(R.string.os_feature_camera_impl_sheets_intro),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
            )
            OsDivider()
            OsListRow(
                title = stringResource(R.string.os_feature_camera_impl_separator_sheet_row),
                subtitle = stringResource(
                    if (sheetFailed) {
                        R.string.os_feature_camera_impl_separator_sheet_failed
                    } else {
                        R.string.os_feature_camera_impl_separator_sheet_subtitle
                    },
                ),
                onClick = {
                    scope.launch {
                        val file = withContext(Dispatchers.Default) {
                            runCatching { SeparatorSheetPdf.write(context) }.getOrNull()
                        }
                        sheetFailed = file == null || !SeparatorSheetPdf.share(context, file)
                    }
                },
            )
            OsDivider()
            OsListRow(
                title = stringResource(R.string.os_feature_camera_impl_asn_labels_row),
                subtitle = if (labelsFailed) {
                    stringResource(R.string.os_feature_camera_impl_separator_sheet_failed)
                } else {
                    stringResource(
                        R.string.os_feature_camera_impl_asn_labels_subtitle,
                        app.openscanner.core.domain.stack.SeparatorReader.asnLabel(state.nextAsnLabel),
                    )
                },
                onClick = {
                    // One sheet at a time, its numbers taken from the stored counter as the sheet is made; a sheet that
                    // could not be made or handed on gives its numbers back. The app cannot see whether the sheet was then
                    // printed, so a share sheet that is opened counts as a sheet given out.
                    if (!labelsBusy) {
                        labelsBusy = true
                        scope.launch {
                            try {
                                val count = AsnLabelsPdf.PER_SHEET
                                val first = viewModel.reserveAsnLabels(count)
                                val file = withContext(Dispatchers.Default) {
                                    runCatching { AsnLabelsPdf.write(context, first) }.getOrNull()
                                }
                                labelsFailed = file == null || !SeparatorSheetPdf.share(context, file)
                                if (labelsFailed) viewModel.releaseAsnLabels(first, count)
                            } finally {
                                labelsBusy = false
                            }
                        }
                    }
                },
            )
            OsDivider()
        }
    }
}
