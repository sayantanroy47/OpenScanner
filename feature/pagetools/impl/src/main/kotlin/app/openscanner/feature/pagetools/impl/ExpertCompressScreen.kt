// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import app.openscanner.core.designsystem.component.OsProgressCard
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.osPageOf
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel
import kotlin.math.roundToInt

/**
 * The expert compression panel for one PDF document (FR-PDF-020): each image's resolution and quality, the font, object-stream and
 * thumbnail switches, a size preview, and the write over the file itself. The file is kept as a version before it changes.
 */
@Composable
fun ExpertCompressScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<ExpertCompressViewModel>(
        key = "pdf-expert-${documentId.value}",
        extras = documentId.asPdfExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val closeLabel = stringResource(R.string.os_feature_pagetools_impl_cd_close)
    // An overwrite offers Undo, backed by the version it kept (Y1, D4): "Versions" keeps the original either way.
    val undoHost = app.openscanner.core.ui.LocalUndoHost.current
    val appliedMessage = stringResource(R.string.os_feature_pagetools_impl_expert_undo_message)
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    androidx.compose.runtime.LaunchedEffect(state.undoToken) {
        val kept = state.undoVersionId ?: return@LaunchedEffect
        undoHost?.showUndo(appliedMessage, undoLabel) { viewModel.undoApply(kept) }
        viewModel.undoOffered()
    }

    OsScreen(
        title = stringResource(R.string.os_feature_pagetools_impl_expert_title),
        subtitle = state.title.ifEmpty { null },
        modifier = modifier,
        trailing = { OsIconButton(icon = OsIcons.Close, contentDescription = closeLabel, onClick = onBack) },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            when (state.status) {
                OrganizeStatus.LOADING -> PdfIntro(stringResource(R.string.os_feature_pagetools_impl_opening))

                OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> PasswordGate(
                    status = state.status,
                    onOpen = { viewModel.onAction(ExpertCompressAction.Unlock(it)) },
                )

                OrganizeStatus.FAILED -> PdfErrorLine(state.errorKey.orEmpty())

                OrganizeStatus.READY, OrganizeStatus.SAVING -> ExpertForm(
                    state = state,
                    onAction = viewModel::onAction,
                    onDone = onDone,
                )
            }
            state.errorKey?.takeIf { state.status != OrganizeStatus.FAILED }?.let { PdfErrorLine(it) }
        }
    }
}

@Composable
private fun ExpertForm(
    state: ExpertCompressUiState,
    onAction: (ExpertCompressAction) -> Unit,
    onDone: () -> Unit,
) {
    val settingsLocked = state.busy || state.applied
    LazyColumn(Modifier.fillMaxWidth()) {
        item(key = "intro") {
            Column(Modifier.fillMaxWidth()) {
                PdfIntro(stringResource(R.string.os_feature_pagetools_impl_expert_intro))
                PdfIntro(stringResource(R.string.os_feature_pagetools_impl_compress_original, byteText(state.originalBytes)))
            }
        }
        item(key = "images-header") {
            OsSectionHeader(text = stringResource(R.string.os_feature_pagetools_impl_expert_images))
        }
        if (state.rows.isEmpty()) {
            item(key = "no-images") { PdfIntro(stringResource(R.string.os_feature_pagetools_impl_expert_none)) }
        }
        items(state.rows, key = { it.key }) { row ->
            ImageRow(row = row, enabled = !settingsLocked, onAction = onAction)
        }
        item(key = "file-header") {
            OsSectionHeader(text = stringResource(R.string.os_feature_pagetools_impl_expert_file))
        }
        item(key = "subset") {
            OsSwitchRow(
                title = stringResource(R.string.os_feature_pagetools_impl_expert_subset),
                subtitle = stringResource(R.string.os_feature_pagetools_impl_expert_subset_note),
                checked = state.subsetFonts,
                onCheckedChange = { onAction(ExpertCompressAction.SetSubsetFonts(it)) },
                enabled = !settingsLocked,
            )
        }
        item(key = "object-streams") {
            OsSwitchRow(
                title = stringResource(R.string.os_feature_pagetools_impl_expert_object_streams),
                subtitle = stringResource(R.string.os_feature_pagetools_impl_expert_object_streams_note),
                checked = state.objectStreams,
                onCheckedChange = { onAction(ExpertCompressAction.SetObjectStreams(it)) },
                enabled = !settingsLocked,
            )
        }
        item(key = "thumbnails") {
            OsSwitchRow(
                title = stringResource(R.string.os_feature_pagetools_impl_expert_thumbnails),
                subtitle = stringResource(R.string.os_feature_pagetools_impl_expert_thumbnails_note),
                checked = state.dropThumbnails,
                onCheckedChange = { onAction(ExpertCompressAction.SetDropThumbnails(it)) },
                enabled = !settingsLocked,
            )
        }
        item(key = "preview") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_pagetools_impl_expert_measure),
                    onClick = { onAction(ExpertCompressAction.Preview) },
                    enabled = !settingsLocked && !state.predicting,
                )
                val predicted = state.predictedBytes
                Text(
                    text = if (predicted != null) {
                        stringResource(
                            R.string.os_feature_pagetools_impl_expert_predicted,
                            byteText(predicted),
                            byteText(state.originalBytes),
                        )
                    } else {
                        stringResource(R.string.os_feature_pagetools_impl_expert_measure_note)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        // A measurement or an in-place write counts its files or pages as it goes, and can be stopped (R10b-011).
        if ((state.busy || state.predicting) && state.progressTotal > 0) {
            item(key = "working") {
                OsProgressCard(
                    title = stringResource(
                        if (state.busy) {
                            R.string.os_feature_pagetools_impl_compress_working
                        } else {
                            R.string.os_feature_pagetools_impl_expert_measuring
                        },
                    ),
                    fraction = writeFraction(state.progressDone, state.progressTotal),
                    count = osPageOf(state.progressDone, state.progressTotal),
                    canLeave = false,
                    onStop = { onAction(ExpertCompressAction.Stop) },
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
        }
        item(key = "apply") {
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_pagetools_impl_expert_apply),
                onClick = { onAction(ExpertCompressAction.Apply) },
                enabled = !settingsLocked && !state.encrypted,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
            )
        }
        if (state.encrypted) {
            item(key = "encrypted") { PdfIntro(stringResource(R.string.os_feature_pagetools_impl_expert_encrypted)) }
        }
        if (state.applied) {
            item(key = "applied") {
                Column(Modifier.fillMaxWidth()) {
                    PdfIntro(stringResource(R.string.os_feature_pagetools_impl_expert_applied))
                    state.appliedBytes?.let { PdfIntro(stringResource(R.string.os_feature_pagetools_impl_expert_now_size, byteText(it))) }
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_pagetools_impl_done),
                        onClick = onDone,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** One image: where it is, what it is drawn at, and the resolution and quality the person chose for it. */
@Composable
private fun ImageRow(
    row: ExpertImageRow,
    enabled: Boolean,
    onAction: (ExpertCompressAction) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.os_feature_pagetools_impl_expert_row_title, row.pageIndex + 1, row.pixelWidth, row.pixelHeight),
            style = MaterialTheme.typography.titleSmall,
            color = OsTheme.colors.ink,
        )
        val drawn = row.dpi
        Text(
            text = if (drawn != null) {
                stringResource(R.string.os_feature_pagetools_impl_expert_row_drawn, drawn.roundToInt(), byteText(row.storedBytes))
            } else {
                stringResource(R.string.os_feature_pagetools_impl_expert_row_not_drawn, byteText(row.storedBytes))
            },
            style = MaterialTheme.typography.bodySmall,
            color = OsTheme.colors.inkMuted,
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DPI_CHOICES.forEach { dpi ->
                OsChip(
                    text = stringResource(R.string.os_feature_pagetools_impl_expert_dpi_chip, dpi),
                    onClick = { onAction(ExpertCompressAction.SetImage(row.key, dpi, row.quality)) },
                    selected = row.touched && row.targetDpi == dpi,
                    enabled = enabled,
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QUALITY_CHOICES.forEach { quality ->
                OsChip(
                    text = stringResource(R.string.os_feature_pagetools_impl_expert_quality_chip, quality),
                    onClick = { onAction(ExpertCompressAction.SetImage(row.key, row.targetDpi, quality)) },
                    selected = row.touched && row.quality == quality,
                    enabled = enabled,
                )
            }
        }
        if (row.touched) {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_expert_row_target, row.targetDpi, row.quality),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.ink,
                modifier = Modifier.padding(top = 4.dp),
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_pagetools_impl_expert_keep),
                onClick = { onAction(ExpertCompressAction.KeepImage(row.key)) },
                enabled = enabled,
            )
        } else {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_expert_row_untouched),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkFaint,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** The resolutions the panel offers for an image, in dots per inch. */
internal val DPI_CHOICES: List<Int> = listOf(72, 100, 150, 200, 300)

/** The JPEG qualities the panel offers for an image. */
internal val QUALITY_CHOICES: List<Int> = listOf(50, 75, 90)
