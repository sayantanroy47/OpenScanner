// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import app.openscanner.core.domain.convert.PdfToImagesOptions
import app.openscanner.core.domain.convert.PictureFormat
import app.openscanner.core.ui.LocalDragOutSource
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.rememberWorkbenchSheetState

/**
 * The PDF to pictures tool (FR-CNV-002), wired to its ViewModel, on the workbench (R.14b).
 *
 * The PDF is the one the person chose, or the document it was opened on from Do more: that document's PDF comes through the drag
 * source (the same token a drag carries), and is copied in as a picked file, so the library's own file is never touched. The content
 * is in [PdfToImagesContent] so a screenshot can draw it from a plain state.
 */
@Composable
fun PdfToImagesScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    documentId: String? = null,
    pickedUri: String? = null,
) {
    val viewModel = osViewModel<PdfToImagesViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val dragSource = LocalDragOutSource.current
    OpenedWithFile(
        uri = remember(documentId, pickedUri, dragSource) {
            openedUri(pickedUri, documentId) { dragSource?.documentUri(it) }
        },
    ) { uri ->
        viewModel.onAction(PdfToImagesAction.Picked(uri))
    }
    PdfToImagesContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}

/** The file a screen was opened on: the picked file, or the document's PDF as the drag source names it. */
internal inline fun openedUri(pickedUri: String?, documentId: String?, documentUri: (String) -> Uri?): Uri? =
    pickedUri?.let(Uri::parse) ?: documentId?.let(documentUri)

/** The screen with its state given: the PDF on the desk, the picture format and output, Advanced for sharpness and pages. */
@Composable
fun PdfToImagesContent(
    state: PdfToImagesUiState,
    onAction: (PdfToImagesAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val resolver = context.contentResolver
    val undoHost = LocalUndoHost.current
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onAction(PdfToImagesAction.Picked(uri))
    }
    // A ZIP that fails to save is removed again, the same as a document (a folder of pictures is not one file to remove). Kept across a
    // rotation, so a ZIP that fails after one is still removed.
    val zipDestination = rememberSaveable(resolver, saver = SaveDestination.saver(resolver)) { SaveDestination(resolver) }
    LaunchedEffect(state.phase) { zipDestination.onPhase(state.phase) }
    // The name the system gave the ZIP, for the Done card: the system may have changed it (DF1-023).
    var savedZipName by rememberSaveable { mutableStateOf<String?>(null) }
    // The ZIP is created by name and written through the stream the provider opens for it.
    val zipSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            val stream = zipDestination.open(uri)
            if (stream == null) {
                // The provider would not open the file the dialog made: the person is told, rather than the tap doing nothing.
                undoHost?.show(resources.getString(R.string.os_feature_convert_impl_failure_write))
            } else {
                savedZipName = SavedFile.of(resolver, uri)?.name
                onAction(PdfToImagesAction.SaveZip(stream))
            }
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            savedZipName = null
            onAction(PdfToImagesAction.SaveFolder(FolderPictureSink(resolver, tree)))
        }
    }

    val working = state.phase == ConvertPhase.Working
    val options = state.options
    val hasSource = state.source != null
    val lossyFormat = options.format != PictureFormat.PNG
    val defaultStem = stringResource(R.string.os_feature_convert_impl_pdf_title)
    val saveName = "${stemOf(state.source?.displayName, defaultStem)}.zip"
    val startSave: () -> Unit = {
        if (options.asZip) zipSaver.launch(saveName) else folderPicker.launch(null)
    }
    val source = state.source

    OsWorkbench(
        title = stringResource(R.string.os_feature_convert_impl_pdf_title),
        meta = stringResource(R.string.os_feature_convert_impl_pdf_subtitle),
        onBack = onBack,
        primaryLabel = stringResource(R.string.os_feature_convert_impl_pdf_save),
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
                    stringResource(R.string.os_feature_convert_impl_format_jpg) to PictureFormat.JPG,
                    stringResource(R.string.os_feature_convert_impl_format_png) to PictureFormat.PNG,
                    stringResource(R.string.os_feature_convert_impl_format_webp) to PictureFormat.WEBP,
                ),
                selected = options.format,
                enabled = !working,
                onPick = { onAction(PdfToImagesAction.SetFormat(it)) },
            )
            ConvertLabel(stringResource(R.string.os_feature_convert_impl_pdf_section_output))
            ConvertChoices(
                choices = listOf(
                    stringResource(R.string.os_feature_convert_impl_pdf_output_per_page) to false,
                    stringResource(R.string.os_feature_convert_impl_pdf_output_zip) to true,
                ),
                selected = options.asZip,
                enabled = !working,
                onPick = { onAction(PdfToImagesAction.SetAsZip(it)) },
            )
        },
        job = convertJob(
            phase = state.phase,
            workingTitle = stringResource(R.string.os_feature_convert_impl_pdf_working),
            doneTitle = when {
                state.stopped -> stringResource(R.string.os_feature_convert_impl_pdf_stopped_title)
                else -> savedZipName ?: stringResource(R.string.os_feature_convert_impl_pdf_done_title)
            },
            doneWhere = when {
                state.stopped && options.asZip -> pluralStringResource(
                    R.plurals.os_feature_convert_impl_pdf_stopped_where,
                    state.saved,
                    state.saved,
                )

                state.stopped -> pluralStringResource(R.plurals.os_feature_convert_impl_pdf_stopped_folder, state.saved, state.saved)

                else -> pluralStringResource(R.plurals.os_feature_convert_impl_pdf_saved, state.saved, state.saved)
            },
            fraction = progressFraction(state.progressDone, state.progressTotal),
            count = progressCount(state.progressDone, state.progressTotal),
            nextLabel = stringResource(R.string.os_feature_convert_impl_done_back),
            onNext = {
                onAction(PdfToImagesAction.Reset)
                onBack()
            },
            onTryAgain = startSave,
            // A ZIP keeps the pages written before a stop, so the person can end it early with a finished archive (A5-018). A folder keeps
            // the pictures written before the stop too. The stop is the workbench's own, beside the progress, where every other converter offers it.
            onStop = if (options.asZip) ({ onAction(PdfToImagesAction.StopZip) }) else ({ onAction(PdfToImagesAction.Stop) }),
        ),
        sheetState = rememberWorkbenchSheetState(),
        advancedInside = listOf(
            stringResource(R.string.os_feature_convert_impl_advanced_sharpness),
            stringResource(R.string.os_feature_convert_impl_advanced_pages),
        ),
        advanced = {
            ConvertLabel(stringResource(R.string.os_feature_convert_impl_pdf_section_dpi))
            ConvertChoices(
                choices = PdfToImagesOptions.DPI_CHOICES.map { dpi ->
                    stringResource(R.string.os_feature_convert_impl_pdf_dpi_value, dpi) to dpi
                },
                selected = options.dpi,
                enabled = !working,
                onPick = { onAction(PdfToImagesAction.SetDpi(it)) },
            )
            if (lossyFormat) {
                ConvertLabel(stringResource(R.string.os_feature_convert_impl_pdf_section_quality))
                ConvertChoices(
                    choices = listOf(
                        stringResource(R.string.os_feature_convert_impl_quality_smaller) to 70,
                        stringResource(R.string.os_feature_convert_impl_quality_balanced) to PdfToImagesOptions.DEFAULT_QUALITY,
                        stringResource(R.string.os_feature_convert_impl_quality_sharper) to 100,
                    ),
                    selected = options.quality,
                    enabled = !working,
                    onPick = { onAction(PdfToImagesAction.SetQuality(it)) },
                )
            }
            ConvertLabel(stringResource(R.string.os_feature_convert_impl_pdf_pages_label))
            OutlinedTextField(
                value = state.pagesText,
                onValueChange = { onAction(PdfToImagesAction.SetPages(it)) },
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
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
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

/** The chosen file's name without its extension, for the ZIP's name; [fallback] when nothing is chosen. */
private fun stemOf(name: String?, fallback: String): String =
    name?.substringBeforeLast('.')?.ifBlank { fallback } ?: fallback
