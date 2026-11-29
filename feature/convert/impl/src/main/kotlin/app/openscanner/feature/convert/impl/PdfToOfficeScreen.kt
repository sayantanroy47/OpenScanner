// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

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
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.LocalDragOutSource
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.rememberWorkbenchSheetState
import app.openscanner.engine.office.OfficeFormat

/**
 * The PDF to document tool (M5 5.3), wired to its ViewModel, on the workbench (R.14b).
 *
 * The PDF is the one the person chose, or the document it was opened on from Do more (see [openedUri]). The format is one row that
 * opens a sheet of the six formats, because six answers are more than a segmented control holds. The file is named and saved by the
 * screen, which holds the content resolver.
 */
@Composable
fun PdfToOfficeScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    documentId: String? = null,
    pickedUri: String? = null,
) {
    val viewModel = osViewModel<PdfToOfficeViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val dragSource = LocalDragOutSource.current
    OpenedWithFile(
        uri = remember(documentId, pickedUri, dragSource) {
            openedUri(pickedUri, documentId) { dragSource?.documentUri(it) }
        },
    ) { uri ->
        viewModel.onAction(PdfToOfficeAction.Picked(uri))
    }
    PdfToOfficeContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}

/** The screen with its state given: the PDF on the desk, the format sheet, the pages under Advanced, and the one save action. */
@Composable
fun PdfToOfficeContent(
    state: PdfToOfficeUiState,
    onAction: (PdfToOfficeAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val resolver = context.contentResolver
    val undoHost = LocalUndoHost.current
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onAction(PdfToOfficeAction.Picked(uri))
    }
    // A save that fails removes the empty file the save dialog made under the chosen name. Kept across a rotation, so a save that fails
    // after one still removes its file.
    val destination = rememberSaveable(resolver, saver = SaveDestination.saver(resolver)) { SaveDestination(resolver) }
    LaunchedEffect(state.phase) { destination.onPhase(state.phase) }
    // The file is created with the format's own type, so the launcher is made again when the format changes.
    // The file the save made, as the system named it, for the Done card: the system may have changed the name (DF1-023). Kept across a rotation.
    var savedName by rememberSaveable { mutableStateOf<String?>(null) }
    var savedFolder by rememberSaveable { mutableStateOf<String?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(state.format.mimeType)) { uri ->
        if (uri != null) {
            val stream = destination.open(uri)
            if (stream == null) {
                // The provider would not open the file the dialog made: the person is told, rather than the tap doing nothing.
                undoHost?.show(resources.getString(R.string.os_feature_convert_impl_failure_write))
            } else {
                val saved = SavedFile.of(resolver, uri)
                savedName = saved?.name
                savedFolder = saved?.folder
                onAction(PdfToOfficeAction.Save(stream))
            }
        }
    }
    val working = state.phase == ConvertPhase.Working
    val hasSource = state.source != null
    val defaultStem = stringResource(R.string.os_feature_convert_impl_pdf_title)
    val saveName = "${stemOf(state.source?.displayName, defaultStem)}.${state.format.extension}"
    val startSave: () -> Unit = { saver.launch(saveName) }
    val source = state.source
    val formatChoices = listOf(
        stringResource(R.string.os_feature_convert_impl_office_format_docx) to OfficeFormat.DOCX,
        stringResource(R.string.os_feature_convert_impl_office_format_pptx) to OfficeFormat.PPTX,
        stringResource(R.string.os_feature_convert_impl_office_format_html) to OfficeFormat.HTML,
        stringResource(R.string.os_feature_convert_impl_office_format_markdown) to OfficeFormat.MARKDOWN,
        stringResource(R.string.os_feature_convert_impl_office_format_json) to OfficeFormat.JSON,
        stringResource(R.string.os_feature_convert_impl_office_format_epub) to OfficeFormat.EPUB,
        stringResource(R.string.os_feature_convert_impl_office_format_xlsx) to OfficeFormat.XLSX,
        stringResource(R.string.os_feature_convert_impl_office_format_txt) to OfficeFormat.TXT,
    )
    val formatLabel = formatChoices.firstOrNull { it.second == state.format }?.first.orEmpty()

    OsWorkbench(
        title = stringResource(R.string.os_feature_convert_impl_office_title),
        meta = stringResource(R.string.os_feature_convert_impl_office_subtitle),
        onBack = onBack,
        primaryLabel = stringResource(R.string.os_feature_convert_impl_office_save),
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
            ConvertChoiceRow(
                label = stringResource(R.string.os_feature_convert_impl_pdf_section_format),
                selectedLabel = formatLabel,
                choices = formatChoices,
                selected = state.format,
                enabled = !working,
                onPick = { onAction(PdfToOfficeAction.SetFormat(it)) },
            )
            if (state.format == OfficeFormat.MARKDOWN) {
                Text(
                    text = stringResource(R.string.os_feature_convert_impl_office_note_markdown),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        job = convertJob(
            phase = state.phase,
            workingTitle = stringResource(R.string.os_feature_convert_impl_office_saving),
            // The Done card names the file as saved and its folder, and says "saved" only once (DF1-023).
            doneTitle = savedName ?: stringResource(R.string.os_feature_convert_impl_office_done_title),
            doneWhere = savedFolder?.let { folder ->
                stringResource(R.string.os_feature_convert_impl_office_saved_in, folder)
            } ?: stringResource(R.string.os_feature_convert_impl_office_saved_elsewhere),
            fraction = progressFraction(state.progressDone, state.progressTotal),
            count = progressCount(state.progressDone, state.progressTotal),
            nextLabel = stringResource(R.string.os_feature_convert_impl_done_back),
            onNext = onBack,
            onTryAgain = startSave,
            onStop = { onAction(PdfToOfficeAction.Stop) },
        ),
        sheetState = rememberWorkbenchSheetState(),
        advancedInside = listOf(
            stringResource(R.string.os_feature_convert_impl_advanced_pages),
            stringResource(R.string.os_feature_convert_impl_advanced_review),
        ),
        advanced = {
            // The check of scanned text, remembered across sessions (C4): "Do not check again" in the check turns it off, and this
            // is where it is turned back on.
            OsSwitchRow(
                title = stringResource(R.string.os_feature_convert_impl_review_wanted),
                subtitle = stringResource(R.string.os_feature_convert_impl_review_wanted_detail),
                checked = state.reviewWanted,
                onCheckedChange = { onAction(PdfToOfficeAction.SetReviewWanted(it)) },
                enabled = !working,
            )
            ConvertLabel(stringResource(R.string.os_feature_convert_impl_pdf_pages_label))
            OutlinedTextField(
                value = state.pagesText,
                onValueChange = { onAction(PdfToOfficeAction.SetPages(it)) },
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
    // A scanned PDF's text is checked before the document is written, when the person has not turned the check off (G-005).
    state.review?.let { reading ->
        RecognisedTextReview(
            reading = reading,
            onEdit = { index, text -> onAction(PdfToOfficeAction.ReviewEdit(index, text)) },
            onWrite = { skipChecks -> onAction(PdfToOfficeAction.ReviewWrite(skipChecks)) },
            onCancel = { onAction(PdfToOfficeAction.ReviewCancel) },
        )
    }
}

/** The chosen file's name without its extension, for the saved file's name; [fallback] when nothing is chosen. */
private fun stemOf(name: String?, fallback: String): String =
    name?.substringBeforeLast('.')?.ifBlank { fallback } ?: fallback
