// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.CrashReporter
import app.openscanner.core.common.launchSafely
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.diagnostics.DiagnosticsProvider
import app.openscanner.core.domain.diagnostics.DiagnosticsReport
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** What the diagnostics screen shows (M1 1.25-02). */
data class DiagnosticsUiState(
    val loading: Boolean = true,
    val report: DiagnosticsReport? = null,
    /** True when the last read failed: shown as a failure with Refresh to try again, not as a blank screen. */
    val failed: Boolean = false,
)

/** Reads the report when the screen opens and again when asked (M1 1.25-02). */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class DiagnosticsViewModel(
    private val provider: DiagnosticsProvider,
) : ViewModel() {
    private val state = MutableStateFlow(DiagnosticsUiState())
    val uiState: StateFlow<DiagnosticsUiState> = state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        state.value = state.value.copy(loading = true)
        viewModelScope.launchSafely("DiagnosticsViewModel.refresh") {
            val result = runCatching { provider.report() }
            state.value = DiagnosticsUiState(loading = false, report = result.getOrNull(), failed = result.isFailure)
        }
    }
}

/**
 * Settings -> About -> Diagnostics (M1 1.25-02, FR-SEC-012): the versions, the models, the packs, the background work, the library's
 * counts and the last few hundred events, as lines of text a person can read and, if they choose, share.
 *
 * There is no sending in this screen. **Share** hands the same text to the system's share sheet, so it goes where the person
 * sends it and nowhere else.
 */
@Composable
fun DiagnosticsScreen(
    onBack: () -> Unit,
    onOpenCrashReport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<DiagnosticsViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val undoHost = LocalUndoHost.current
    val shareFailed = stringResource(R.string.os_feature_settings_impl_share_failed)
    val hasCrashReport = remember { CrashReporter.hasReport(context) }
    DiagnosticsContent(
        state = state,
        onBack = onBack,
        onRefresh = viewModel::refresh,
        // A share that could not open says so; before, the tap did nothing and the person could not tell why.
        onShare = {
            val report = state.report
            if (report != null && !shareText(context, report.asText())) undoHost?.show(shareFailed)
        },
        onOpenCrashReport = onOpenCrashReport.takeIf { hasCrashReport },
        modifier = modifier,
    )
}

@Composable
internal fun DiagnosticsContent(
    state: DiagnosticsUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
    /** Opens the saved crash report; null when there is none (M1 1.25-03). */
    onOpenCrashReport: (() -> Unit)? = null,
) {
    OsScreen(
        // Pads its own bottom (see its navigationBarsPadding), so the frame does not add the bar again.
        padNavigationBar = false,
        title = stringResource(R.string.os_feature_settings_impl_diagnostics_title),
        subtitle = stringResource(R.string.os_feature_settings_impl_diagnostics_subtitle),
        modifier = modifier,
        onBack = onBack,
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            val report = state.report
            onOpenCrashReport?.let { open ->
                OsListRow(
                    title = stringResource(R.string.os_feature_settings_impl_crash_row),
                    subtitle = stringResource(R.string.os_feature_settings_impl_crash_row_subtitle),
                    onClick = open,
                )
                OsDivider()
            }
            LazyColumn(Modifier.weight(1f)) {
                if (report != null) {
                    items(report.sections, key = { it.title }) { section ->
                        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                            Text(
                                text = section.title,
                                color = OsTheme.colors.inkFaint,
                                style = MaterialTheme.typography.labelSmall,
                            )
                            section.lines.forEach { line ->
                                Text(
                                    text = line,
                                    color = OsTheme.colors.ink,
                                    style = AppType.mono,
                                )
                            }
                        }
                        OsDivider()
                    }
                } else if (state.failed) {
                    item {
                        Text(
                            text = stringResource(R.string.os_feature_settings_impl_diagnostics_failed),
                            color = OsTheme.colors.inkMuted,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                        )
                    }
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
            ) {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_settings_impl_diagnostics_share),
                    onClick = onShare,
                    enabled = report != null && !state.loading,
                    modifier = Modifier.weight(1f),
                )
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_settings_impl_diagnostics_refresh),
                    onClick = onRefresh,
                    enabled = !state.loading,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** Hands [text] to the system's share sheet as a small text file, through the app's own provider and a temporary grant. */
internal fun shareText(
    context: Context,
    text: String,
    // Named for the moment it was made, so two reports sent a week apart are two files, not one overwritten (M1 1.25-02).
    name: String = "openscanner-diagnostics-" +
        java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", java.util.Locale.ROOT).format(java.util.Date()) + ".txt",
): Boolean = runCatching {
    val file = File(File(context.cacheDir, "export").apply { mkdirs() }, name)
    file.writeText(text)
    val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri)
        // The read grant reaches the chosen app through the clip data, as the platform's share helpers do; a grant that rides on
        // EXTRA_STREAM alone is not carried through the chooser by every receiving app.
        .apply { clipData = ClipData.newRawUri("", uri) }
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
}.getOrDefault(false)
