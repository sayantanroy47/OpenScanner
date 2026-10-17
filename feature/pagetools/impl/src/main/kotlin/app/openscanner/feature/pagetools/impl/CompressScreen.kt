// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.item
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.pdf.CompressPreset
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel

/** Compresses one PDF document (FR-PDF-004): a preset, or a size limit the writer searches for, with the predicted size shown first. */
@Composable
fun CompressScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<CompressViewModel>(
        key = "pdf-compress-${documentId.value}",
        extras = documentId.asPdfExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val closeLabel = stringResource(R.string.os_feature_pagetools_impl_cd_close)

    OsScreen(
        title = stringResource(R.string.os_feature_pagetools_impl_compress_title),
        subtitle = state.title.ifEmpty { null },
        modifier = modifier,
        trailing = { OsIconButton(icon = OsIcons.Close, contentDescription = closeLabel, onClick = onBack) },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            when (state.status) {
                OrganizeStatus.LOADING -> PdfIntro(stringResource(R.string.os_feature_pagetools_impl_busy))

                OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> PasswordGate(
                    status = state.status,
                    onOpen = { viewModel.onAction(CompressAction.Unlock(it)) },
                )

                OrganizeStatus.FAILED -> PdfErrorLine(state.errorKey.orEmpty())

                OrganizeStatus.READY, OrganizeStatus.SAVING -> {
                    if (state.resultDocumentId != null) {
                        PdfIntro(stringResource(R.string.os_feature_pagetools_impl_compress_done))
                        OsPrimaryButton(
                            text = stringResource(R.string.os_feature_pagetools_impl_done),
                            onClick = onDone,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
                        )
                    } else {
                        CompressForm(state = state, onAction = viewModel::onAction)
                    }
                }
            }
            state.errorKey?.let { PdfErrorLine(it) }
        }
    }
}

@Composable
private fun CompressForm(state: CompressUiState, onAction: (CompressAction) -> Unit) {
    PdfIntro(stringResource(R.string.os_feature_pagetools_impl_compress_original, byteText(state.originalBytes)))
    LazyRow(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(CompressPreset.entries, key = { it.name }) { preset ->
            OsChip(
                text = stringResource(presetLabelRes(preset)),
                onClick = { onAction(CompressAction.ChoosePreset(preset)) },
                selected = !state.targetMode && state.preset == preset,
            )
        }
        item(key = "target") {
            OsChip(
                text = stringResource(R.string.os_feature_pagetools_impl_compress_target_chip),
                onClick = { onAction(CompressAction.ChooseTarget) },
                selected = state.targetMode,
            )
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        if (state.targetMode) {
            PdfTextField(
                value = state.targetMbText,
                onValueChange = { onAction(CompressAction.SetTargetMb(it)) },
                label = stringResource(R.string.os_feature_pagetools_impl_compress_target_label),
            )
            OsSecondaryButton(
                text = stringResource(R.string.os_feature_pagetools_impl_compress_apply),
                onClick = { onAction(CompressAction.ApplyTarget) },
                enabled = !state.busy,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (state.chosen != null && !state.targetReached) {
                PdfIntro(stringResource(R.string.os_feature_pagetools_impl_compress_unreached))
            }
        }
        val predicted = state.predictedBytes
        if (predicted != null) {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_compress_predicted, byteText(predicted)),
                style = MaterialTheme.typography.titleSmall,
                color = OsTheme.colors.ink,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_compress_pick),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_pagetools_impl_compress_run),
        onClick = { onAction(CompressAction.Compress) },
        enabled = state.chosen != null && !state.busy,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
    )
}

/** A size in the unit a person reads it in: kilobytes below a megabyte, megabytes above. */
@Composable
internal fun byteText(bytes: Long): String {
    val megabyte = 1_048_576.0
    return if (bytes >= megabyte) {
        stringResource(R.string.os_feature_pagetools_impl_size_megabytes, "%.1f".format(bytes / megabyte))
    } else {
        stringResource(R.string.os_feature_pagetools_impl_size_kilobytes, "%.0f".format(bytes / 1024.0))
    }
}

private fun presetLabelRes(preset: CompressPreset): Int = when (preset) {
    CompressPreset.HIGH_QUALITY -> R.string.os_feature_pagetools_impl_preset_high
    CompressPreset.BALANCED -> R.string.os_feature_pagetools_impl_preset_balanced
    CompressPreset.SMALL -> R.string.os_feature_pagetools_impl_preset_small
    CompressPreset.SMALLEST -> R.string.os_feature_pagetools_impl_preset_smallest
    CompressPreset.GRAYSCALE -> R.string.os_feature_pagetools_impl_preset_grayscale
    CompressPreset.BLACK_AND_WHITE -> R.string.os_feature_pagetools_impl_preset_black_and_white
}
