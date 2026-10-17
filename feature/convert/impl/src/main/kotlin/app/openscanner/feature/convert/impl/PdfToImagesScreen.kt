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
import androidx.compose.ui.res.pluralStringResource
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
import app.openscanner.core.domain.convert.PdfToImagesOptions
import app.openscanner.core.domain.convert.PictureFormat
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.osViewModel

/**
 * The PDF to pictures tool (FR-CNV-002), wired to its ViewModel.
 *
 * Choosing the PDF, and where the pictures go, are the system's pickers: the screen launches them and hands the result
 * to the ViewModel. The content is in [PdfToImagesContent] so a screenshot can draw it from a plain state.
 */
@Composable
fun PdfToImagesScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<PdfToImagesViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    PdfToImagesContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}

/** The screen with its state given: the chosen PDF, the options, the page range and the one save action. */
@Composable
fun PdfToImagesContent(
    state: PdfToImagesUiState,
    onAction: (PdfToImagesAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val resolver = LocalContext.current.contentResolver
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onAction(PdfToImagesAction.Picked(uri))
    }
    // The ZIP is created by name and written through the stream the provider opens for it.
    val zipSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            resolver.openOutputStream(uri)?.let { onAction(PdfToImagesAction.SaveZip(it)) }
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) onAction(PdfToImagesAction.SaveFolder(FolderPictureSink(resolver, tree)))
    }

    val working = state.phase == ConvertPhase.Working
    val done = state.phase == ConvertPhase.Done
    val options = state.options
    val hasSource = state.source != null
    val lossyFormat = options.format != PictureFormat.PNG
    val defaultStem = stringResource(R.string.os_feature_convert_impl_pdf_title)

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
                text = stringResource(R.string.os_feature_convert_impl_pdf_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = stringResource(R.string.os_feature_convert_impl_pdf_subtitle),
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
                title = stringResource(R.string.os_feature_convert_impl_pdf_title),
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
                        Text(
                            text = pluralStringResource(
                                R.plurals.os_feature_convert_impl_pdf_pages,
                                state.pageCount,
                                state.pageCount,
                            ),
                            color = OsTheme.colors.inkFaint,
                            style = MaterialTheme.typography.bodySmall,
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
                val jpg = stringResource(R.string.os_feature_convert_impl_format_jpg)
                val png = stringResource(R.string.os_feature_convert_impl_format_png)
                val webp = stringResource(R.string.os_feature_convert_impl_format_webp)
                ChoiceRow(
                    listOf(jpg to PictureFormat.JPG, png to PictureFormat.PNG, webp to PictureFormat.WEBP),
                    selected = options.format,
                    enabled = !working,
                ) { onAction(PdfToImagesAction.SetFormat(it)) }
            }

            OptionGroup(stringResource(R.string.os_feature_convert_impl_pdf_section_dpi)) {
                ChoiceRow(
                    PdfToImagesOptions.DPI_CHOICES.map { dpi ->
                        stringResource(R.string.os_feature_convert_impl_pdf_dpi_value, dpi) to dpi
                    },
                    selected = options.dpi,
                    enabled = !working,
                ) { onAction(PdfToImagesAction.SetDpi(it)) }
            }

            if (lossyFormat) {
                OptionGroup(stringResource(R.string.os_feature_convert_impl_pdf_section_quality)) {
                    ChoiceRow(
                        listOf(
                            stringResource(R.string.os_feature_convert_impl_quality_smaller) to 70,
                            stringResource(R.string.os_feature_convert_impl_quality_balanced) to PdfToImagesOptions.DEFAULT_QUALITY,
                            stringResource(R.string.os_feature_convert_impl_quality_sharper) to 100,
                        ),
                        selected = options.quality,
                        enabled = !working,
                    ) { onAction(PdfToImagesAction.SetQuality(it)) }
                }
            }

            OptionGroup(stringResource(R.string.os_feature_convert_impl_pdf_pages_label)) {
                OutlinedTextField(
                    value = state.pagesText,
                    onValueChange = { onAction(PdfToImagesAction.SetPages(it)) },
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

            OptionGroup(stringResource(R.string.os_feature_convert_impl_pdf_section_output)) {
                val perPage = stringResource(R.string.os_feature_convert_impl_pdf_output_per_page)
                val zip = stringResource(R.string.os_feature_convert_impl_pdf_output_zip)
                ChoiceRow(
                    listOf(perPage to false, zip to true),
                    selected = options.asZip,
                    enabled = !working,
                ) { onAction(PdfToImagesAction.SetAsZip(it)) }
            }

            when (val phase = state.phase) {
                ConvertPhase.Working -> StatusLine(
                    stringResource(
                        R.string.os_feature_convert_impl_pdf_saving,
                        state.progressDone,
                        state.progressTotal,
                    ),
                )

                ConvertPhase.Done -> StatusLine(
                    pluralStringResource(R.plurals.os_feature_convert_impl_pdf_saved, state.saved, state.saved),
                )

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
                        onAction(PdfToImagesAction.Reset)
                        onBack()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_convert_impl_pdf_save),
                    onClick = {
                        if (options.asZip) {
                            zipSaver.launch("${stemOf(state.source?.displayName, defaultStem)}.zip")
                        } else {
                            folderPicker.launch(null)
                        }
                    },
                    enabled = hasSource && state.pagesValid && !working,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** The chosen file's name without its extension, for the ZIP's name; [fallback] when nothing is chosen. */
private fun stemOf(name: String?, fallback: String): String =
    name?.substringBeforeLast('.')?.ifBlank { fallback } ?: fallback
