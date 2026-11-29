// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.convert.ArchivalFormat
import app.openscanner.core.domain.convert.ArchivalOptions
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.rememberWorkbenchSheetState

/**
 * The archival images tool (FR-CNV-013), wired to its ViewModel, on the workbench (R.14b).
 *
 * The three formats are one segmented control: a PNG per page, or a multi-page TIFF in colour or black and white. A PNG is saved to
 * a folder the person chooses; a TIFF to one file. The content is in [ArchivalImagesContent] for a screenshot.
 */
@Composable
fun ArchivalImagesScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    pickedUri: String? = null,
) {
    val viewModel = osViewModel<ArchivalImagesViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    OpenedWithFile(uri = remember(pickedUri) { pickedUri?.let(Uri::parse) }) { uri ->
        viewModel.onAction(ArchivalImagesAction.Picked(uri))
    }
    ArchivalImagesContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}

/** The screen with its state given: the PDF on the desk, the format, the resolution and pages under Advanced, and the one save. */
@Composable
fun ArchivalImagesContent(
    state: ArchivalImagesUiState,
    onAction: (ArchivalImagesAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val resolver = context.contentResolver
    val undoHost = LocalUndoHost.current
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onAction(ArchivalImagesAction.Picked(uri))
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) onAction(ArchivalImagesAction.SavePngFiles(FolderPictureSink(resolver, tree)))
    }
    // A TIFF that fails to save is removed again, so no empty file is left under the name the person chose. Kept across a rotation.
    val tiffDestination = rememberSaveable(resolver, saver = SaveDestination.saver(resolver)) { SaveDestination(resolver) }
    LaunchedEffect(state.phase) { tiffDestination.onPhase(state.phase) }
    // The name the system gave the TIFF, for the Done card: the system may have changed it (DF1-023).
    var savedTiffName by rememberSaveable { mutableStateOf<String?>(null) }
    val tiffSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/tiff")) { uri ->
        if (uri != null) {
            val stream = tiffDestination.open(uri)
            if (stream == null) {
                // The provider would not open the file the dialog made: the person is told, rather than the tap doing nothing.
                undoHost?.show(resources.getString(R.string.os_feature_convert_impl_failure_write))
            } else {
                savedTiffName = SavedFile.of(resolver, uri)?.name
                onAction(ArchivalImagesAction.SaveTiff(stream))
            }
        }
    }

    val working = state.phase == ConvertPhase.Working
    val options = state.options
    val hasSource = state.source != null
    val isPng = options.format == ArchivalFormat.PNG
    val defaultStem = stringResource(R.string.os_feature_convert_impl_archival_title)
    val tiffName = "${stemOf(state.source?.displayName, defaultStem)}.tif"
    val startSave: () -> Unit = {
        if (isPng) folderPicker.launch(null) else tiffSaver.launch(tiffName)
    }
    val source = state.source

    OsWorkbench(
        title = stringResource(R.string.os_feature_convert_impl_archival_title),
        meta = stringResource(R.string.os_feature_convert_impl_archival_subtitle),
        onBack = onBack,
        primaryLabel = stringResource(
            if (isPng) R.string.os_feature_convert_impl_archival_save_png else R.string.os_feature_convert_impl_archival_save_tiff,
        ),
        onPrimary = startSave,
        primaryEnabled = hasSource && state.pagesValid && !working,
        page = {
            if (source == null) {
                ConvertDeskPage(title = stringResource(R.string.os_feature_convert_impl_pdf_choose))
            } else {
                ConvertDeskPage(
                    title = source.displayName,
                    detail = pluralStringResource(R.plurals.os_feature_convert_impl_pdf_pages, state.pageCount, state.pageCount),
                )
            }
        },
        options = {
            ConvertLabel(stringResource(R.string.os_feature_convert_impl_pdf_section_format))
            ConvertChoices(
                choices = listOf(
                    stringResource(R.string.os_feature_convert_impl_format_png) to ArchivalFormat.PNG,
                    stringResource(R.string.os_feature_convert_impl_archival_format_tiff_colour) to ArchivalFormat.TIFF_LZW,
                    stringResource(R.string.os_feature_convert_impl_archival_format_tiff_bilevel) to ArchivalFormat.TIFF_G4,
                ),
                selected = options.format,
                enabled = !working,
                onPick = { onAction(ArchivalImagesAction.SetFormat(it)) },
            )
            Text(
                text = stringResource(
                    when (options.format) {
                        ArchivalFormat.PNG -> R.string.os_feature_convert_impl_archival_note_png
                        ArchivalFormat.TIFF_LZW -> R.string.os_feature_convert_impl_archival_note_tiff_colour
                        ArchivalFormat.TIFF_G4 -> R.string.os_feature_convert_impl_archival_note_tiff_bilevel
                    },
                ),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
            )
        },
        job = convertJob(
            phase = state.phase,
            workingTitle = stringResource(R.string.os_feature_convert_impl_archival_working),
            doneTitle = when {
                state.stopped -> stringResource(R.string.os_feature_convert_impl_pdf_stopped_title)
                else -> savedTiffName ?: stringResource(R.string.os_feature_convert_impl_archival_done_title)
            },
            doneWhere = when {
                state.stopped -> pluralStringResource(R.plurals.os_feature_convert_impl_pdf_stopped_folder, state.saved, state.saved)
                isPng -> pluralStringResource(R.plurals.os_feature_convert_impl_archival_saved_png, state.saved, state.saved)
                else -> pluralStringResource(R.plurals.os_feature_convert_impl_archival_saved_tiff, state.saved, state.saved)
            },
            fraction = progressFraction(state.progressDone, state.progressTotal),
            count = progressCount(state.progressDone, state.progressTotal),
            nextLabel = stringResource(R.string.os_feature_convert_impl_done_back),
            onNext = {
                onAction(ArchivalImagesAction.Reset)
                onBack()
            },
            onTryAgain = startSave,
            onStop = { onAction(ArchivalImagesAction.Stop) },
        ),
        sheetState = rememberWorkbenchSheetState(),
        advancedInside = listOf(
            stringResource(R.string.os_feature_convert_impl_advanced_sharpness),
            stringResource(R.string.os_feature_convert_impl_advanced_pages),
        ),
        advanced = {
            ConvertLabel(stringResource(R.string.os_feature_convert_impl_pdf_section_dpi))
            ConvertChoices(
                choices = ArchivalOptions.DPI_CHOICES.map { dpi ->
                    stringResource(R.string.os_feature_convert_impl_pdf_dpi_value, dpi) to dpi
                },
                selected = options.dpi,
                enabled = !working,
                onPick = { onAction(ArchivalImagesAction.SetDpi(it)) },
            )
            ConvertLabel(stringResource(R.string.os_feature_convert_impl_pdf_pages_label))
            OutlinedTextField(
                value = state.pagesText,
                onValueChange = { onAction(ArchivalImagesAction.SetPages(it)) },
                label = { Text(stringResource(R.string.os_feature_convert_impl_pdf_pages_label)) },
                isError = !state.pagesValid,
                singleLine = true,
                enabled = hasSource && !working,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = if (state.pagesValid) {
                    stringResource(R.string.os_feature_convert_impl_pdf_pages_hint)
                } else {
                    stringResource(R.string.os_feature_convert_impl_pdf_pages_error)
                },
                color = if (state.pagesValid) OsTheme.colors.inkMuted else OsTheme.colors.ink,
                style = MaterialTheme.typography.bodySmall,
            )
        },
        belowPage = {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
            ) {
                OsSecondaryButton(
                    text = stringResource(
                        if (hasSource) R.string.os_feature_convert_impl_pdf_change else R.string.os_feature_convert_impl_pdf_choose,
                    ),
                    onClick = { pdfPicker.launch(arrayOf("application/pdf")) },
                    enabled = !working,
                    icon = OsIcons.Page,
                )
            }
        },
        modifier = modifier,
    )
}

/** The chosen file's name without its extension; [fallback] when nothing is chosen. */
private fun stemOf(name: String?, fallback: String): String =
    name?.substringBeforeLast('.')?.ifBlank { fallback } ?: fallback
