// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.osViewModel
import app.openscanner.engine.office.OfficeExport
import app.openscanner.engine.office.OfficeFormat

/**
 * The PDF to document tool (M5 5.3), wired to its ViewModel.
 *
 * Choosing the PDF, and where the document is saved, are the system's pickers: the screen launches them and hands the result to the
 * ViewModel. The content is in [PdfToOfficeContent] so a screenshot can draw it from a plain state.
 */
@Composable
fun PdfToOfficeScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<PdfToOfficeViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    PdfToOfficeContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}

/** The screen with its state given: the chosen PDF, the format, the page range and the one save action. */
@Composable
fun PdfToOfficeContent(
    state: PdfToOfficeUiState,
    onAction: (PdfToOfficeAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val resolver = LocalContext.current.contentResolver
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onAction(PdfToOfficeAction.Picked(uri))
    }
    // The file is created by name, with the type of the format chosen, and written through the stream the provider opens for it.
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(state.format.mimeType)) { uri ->
        if (uri != null) {
            resolver.openOutputStream(uri)?.let { onAction(PdfToOfficeAction.Save(it)) }
        }
    }

    val working = state.phase == ConvertPhase.Working
    val done = state.phase == ConvertPhase.Done
    val hasSource = state.source != null
    val defaultStem = stringResource(R.string.os_feature_convert_impl_office_title)
    val stem = state.source?.displayName?.substringBeforeLast('.')?.ifBlank { null } ?: defaultStem

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 6.dp, end = 18.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_feature_convert_impl_cd_back),
                onClick = onBack,
            )
            Text(
                text = stringResource(R.string.os_feature_convert_impl_office_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = stringResource(R.string.os_feature_convert_impl_office_subtitle),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 4.dp),
        )

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp),
        ) {
            OsSettingsSectionFrame(
                // The chosen file's heading; the tool's own name ("PDF to pictures") was here on every screen that shares it.
                title = stringResource(R.string.os_feature_convert_impl_source_pdf),
                art = PaperCutArt.PAGE,
            ) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    val source = state.source
                    if (source == null) {
                        Text(
                            text = stringResource(R.string.os_feature_convert_impl_pdf_choose),
                            color = OsTheme.colors.inkFaint,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        Text(
                            text = source.displayName,
                            color = OsTheme.colors.ink,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OsSecondaryButton(
                        text = stringResource(
                            if (hasSource) {
                                R.string.os_feature_convert_impl_pdf_change
                            } else {
                                R.string.os_feature_convert_impl_pdf_choose
                            },
                        ),
                        onClick = { pdfPicker.launch(arrayOf("application/pdf")) },
                        enabled = !working,
                        icon = OsIcons.Page,
                    )
                }
            }

            OptionGroup(stringResource(R.string.os_feature_convert_impl_pdf_section_format)) {
                val docx = stringResource(R.string.os_feature_convert_impl_office_format_docx)
                val pptx = stringResource(R.string.os_feature_convert_impl_office_format_pptx)
                val html = stringResource(R.string.os_feature_convert_impl_office_format_html)
                val markdown = stringResource(R.string.os_feature_convert_impl_office_format_markdown)
                val json = stringResource(R.string.os_feature_convert_impl_office_format_json)
                val epub = stringResource(R.string.os_feature_convert_impl_office_format_epub)
                ChoiceRow(
                    listOf(
                        docx to OfficeFormat.DOCX,
                        pptx to OfficeFormat.PPTX,
                        html to OfficeFormat.HTML,
                        markdown to OfficeFormat.MARKDOWN,
                        json to OfficeFormat.JSON,
                        epub to OfficeFormat.EPUB,
                    ),
                    selected = state.format,
                    enabled = !working,
                ) { onAction(PdfToOfficeAction.SetFormat(it)) }
                Text(
                    text = if (state.format == OfficeFormat.MARKDOWN) {
                        stringResource(R.string.os_feature_convert_impl_office_note_markdown)
                    } else {
                        stringResource(R.string.os_feature_convert_impl_office_note_text)
                    },
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp, start = 4.dp, end = 4.dp),
                )
            }

            OptionGroup(stringResource(R.string.os_feature_convert_impl_pdf_pages_label)) {
                OutlinedTextField(
                    value = state.pagesText,
                    onValueChange = { onAction(PdfToOfficeAction.SetPages(it)) },
                    label = { Text(stringResource(R.string.os_feature_convert_impl_pdf_pages_label)) },
                    supportingText = {
                        Text(
                            text = if (state.pagesValid) {
                                stringResource(R.string.os_feature_convert_impl_pdf_pages_hint)
                            } else {
                                stringResource(R.string.os_feature_convert_impl_pdf_pages_error)
                            },
                        )
                    },
                    isError = !state.pagesValid,
                    singleLine = true,
                    enabled = hasSource && !working,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            when (val phase = state.phase) {
                ConvertPhase.Working -> StatusLine(stringResource(R.string.os_feature_convert_impl_office_saving))

                ConvertPhase.Done -> StatusLine(stringResource(R.string.os_feature_convert_impl_office_saved))

                is ConvertPhase.Failed -> StatusLine(stringResource(phase.failure.messageRes()))

                ConvertPhase.Choosing -> Unit
            }
            Spacer(Modifier.height(24.dp))
        }

        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            if (done) {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_convert_impl_done),
                    onClick = {
                        onAction(PdfToOfficeAction.Reset)
                        onBack()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_convert_impl_office_save),
                    onClick = { saver.launch("${OfficeExport.fileStem(stem)}.${state.format.extension}") },
                    enabled = hasSource && state.pagesValid && !working,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
