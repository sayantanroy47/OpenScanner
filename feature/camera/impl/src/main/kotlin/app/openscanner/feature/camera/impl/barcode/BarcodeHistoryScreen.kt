// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.barcode

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.openscanner.core.data.barcode.BarcodeHistory
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.BarcodeScan
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel
import app.openscanner.engine.barcode.BarcodeContent
import app.openscanner.engine.barcode.BarcodeContentParser
import app.openscanner.engine.barcode.Symbology
import app.openscanner.feature.camera.impl.R
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** What the history screen reads and does (M1 1.7-09). */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class BarcodeHistoryViewModel(private val history: BarcodeHistory) : ViewModel() {
    val scans: StateFlow<List<BarcodeScan>?> = history.observe()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), null)

    fun delete(id: String) {
        viewModelScope.launch { history.delete(id) }
    }

    fun clear() {
        viewModelScope.launch { history.clear() }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

/**
 * What the barcode mode has read, newest first (M1 1.7-09).
 *
 * Each row says what the code was, in the words a person would use - the network's name, the contact's name, the
 * address - and **never shows a Wi-Fi password**: the list is the part of the app most likely to be glanced at over a
 * shoulder. Tapping a row copies the full text; Delete removes it; Clear removes everything, because a scanned boarding
 * pass or a network key is exactly what a person wants to be able to make the app forget.
 */
@Composable
fun BarcodeHistoryScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val viewModel = osViewModel<BarcodeHistoryViewModel>()
    val scans by viewModel.scans.collectAsStateWithLifecycle()
    val runner = BarcodeActionRunner(LocalContext.current)

    OsScreen(
        title = stringResource(R.string.os_feature_camera_impl_history_title),
        modifier = modifier,
        trailing = {
            if (!scans.isNullOrEmpty()) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_camera_impl_history_clear),
                    onClick = viewModel::clear,
                    color = OsTheme.colors.error,
                )
            }
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_close),
                onClick = onBack,
            )
        },
    ) { contentModifier ->
        val list = scans
        Column(contentModifier.fillMaxSize()) {
            when {
                list == null -> Unit

                list.isEmpty() -> OsEmptyState(
                    title = stringResource(R.string.os_feature_camera_impl_history_empty_title),
                    message = stringResource(R.string.os_feature_camera_impl_history_empty_message),
                )

                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(list, key = { it.id }) { scan ->
                        HistoryRow(
                            scan = scan,
                            onCopy = { runner.run(BarcodeAction.Copy(scan.text)) },
                            onDelete = { viewModel.delete(scan.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(scan: BarcodeScan, onCopy: () -> Unit, onDelete: () -> Unit) {
    val summary = summaryOf(scan)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onCopy)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = summary,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(
                    R.string.os_feature_camera_impl_history_row_detail,
                    Symbology.entries.firstOrNull { it.name == scan.symbology }?.label.orEmpty(),
                    whenOf(scan.scannedAtEpochMillis),
                ),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        OsTextButton(text = stringResource(R.string.os_feature_camera_impl_history_delete), onClick = onDelete)
    }
}

/** A line a person can recognise a code by, with no secret in it. */
@Composable
private fun summaryOf(scan: BarcodeScan): String {
    val symbology = Symbology.entries.firstOrNull { it.name == scan.symbology } ?: Symbology.OTHER
    return when (val content = BarcodeContentParser.parse(scan.text, symbology)) {
        is BarcodeContent.WiFi -> stringResource(R.string.os_feature_camera_impl_barcode_wifi, content.ssid)
        is BarcodeContent.Url -> content.url
        is BarcodeContent.Contact -> content.name ?: stringResource(R.string.os_feature_camera_impl_barcode_contact)
        is BarcodeContent.Payment -> stringResource(R.string.os_feature_camera_impl_barcode_payment)
        else -> content.raw
    }
}

private fun whenOf(epochMillis: Long): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(Locale.getDefault())
        .format(java.time.Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()))
