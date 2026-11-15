// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.result

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.app.R
import app.openscanner.core.designsystem.component.ChipTone
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsScreen

/**
 * What is about to go back to the app that asked (M1 1.13-05).
 *
 * The chips are the Share sheet's own Size row, because the question is the same - how small must this be - and a caller that
 * named a limit starts with it selected. The size shown is that of the file, built before anything is sent.
 */
@Composable
fun ReturnScreen(
    viewModel: ReturnViewModel,
    callerName: String?,
    onSend: (android.content.Intent) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(state.result) { state.result?.let(onSend) }

    val artifact = state.artifact
    OsScreen(
        title = stringResource(R.string.return_title),
        subtitle = callerName?.let { stringResource(R.string.return_subtitle, it) },
        modifier = modifier,
    ) { contentModifier ->
        // OsScreen does not scroll its body. At 200 % text the chips, the size and the switch take more than a screen, and the
        // Send and Cancel row sits last, so the body scrolls rather than clipping it (A13c-003).
        Column(contentModifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Text(
                text = pluralStringResource(R.plurals.return_pages, state.pages, state.pages),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )

            SizeChips(selected = state.maxBytes, onSelect = viewModel::setMaxBytes)

            Text(
                text = when {
                    state.estimating -> stringResource(R.string.return_measuring)
                    artifact != null -> Formatter.formatShortFileSize(context, artifact.sizeBytes)
                    else -> "-"
                },
                color = if (state.missedCap) OsTheme.colors.error else OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            if (state.missedCap) {
                Text(
                    text = stringResource(R.string.return_missed_cap),
                    color = OsTheme.colors.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
            if (state.failed) {
                Text(
                    text = stringResource(R.string.return_failed),
                    color = OsTheme.colors.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }

            OsSwitchRow(
                title = stringResource(R.string.return_keep_title),
                subtitle = stringResource(R.string.return_keep_subtitle),
                checked = state.keepCopy,
                onCheckedChange = viewModel::setKeepCopy,
            )

            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                OsPrimaryButton(
                    text = stringResource(R.string.return_send),
                    enabled = state.canSend,
                    onClick = viewModel::send,
                )
                OsTextButton(
                    text = stringResource(R.string.return_cancel),
                    onClick = onCancel,
                    enabled = state.canCancel,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun SizeChips(selected: Long?, onSelect: (Long?) -> Unit) {
    val options = listOf(
        null to R.string.return_size_original,
        MEGABYTE to R.string.return_size_1mb,
        MEGABYTE / 2 to R.string.return_size_500kb,
        MEGABYTE / 5 to R.string.return_size_200kb,
    )
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (bytes, label) ->
            OsChip(
                text = stringResource(label),
                onClick = { onSelect(bytes) },
                selected = selected == bytes,
                tone = ChipTone.INK,
            )
        }
    }
}

private const val MEGABYTE = 1024L * 1024L
