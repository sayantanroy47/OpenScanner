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
import app.openscanner.core.domain.convert.ArchivalFormat
import app.openscanner.core.domain.convert.ArchivalOptions
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.osViewModel

/**
 * The archival images tool (FR-CNV-013), wired to its ViewModel.
 *
 * Choosing the PDF, and where the files go, are the system's pickers: the screen launches them and hands the result to the
 * ViewModel. The content is in [ArchivalImagesContent] so a screenshot can draw it from a plain state.
 */
@Composable
fun ArchivalImagesScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<ArchivalImagesViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    ArchivalImagesContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}

/** The chosen file's name without its extension, for the TIFF's name; [fallback] when nothing is chosen. */
private fun stemOf(name: String?, fallback: String): String =
    name?.substringBeforeLast('.')?.ifBlank { fallback } ?: fallback

/** The screen with its state given: the chosen PDF, the format, the resolution, the page range and the one save action. */
@Composable
fun ArchivalImagesContent(
    state: ArchivalImagesUiState,
    onAction: (ArchivalImagesAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val resolver = LocalContext.current.contentResolver
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onAction(ArchivalImagesAction.Picked(uri))
    }
    // A multi-page TIFF is one file, created by name and written through the stream the provider opens for it.
    val tiffSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/tiff")) { uri ->
        if (uri != null) {
            resolver.openOutputStream(uri)?.let { onAction(ArchivalImagesAction.SaveTiff(it)) }
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) onAction(ArchivalImagesAction.SavePngFiles(FolderPictureSink(resolver, tree)))
    }

    val working = state.phase == ConvertPhase.Working
    val done = state.phase == ConvertPhase.Done
    val options = state.options
    val hasSource = state.source != null
    val defaultStem = stringResource(R.string.os_feature_convert_impl_archival_title)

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
                text = stringResource(R.string.os_feature_convert_impl_archival_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = stringResource(R.string.os_feature_convert_impl_archival_subtitle),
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
                val png = stringResource(R.string.os_feature_convert_impl_format_png)
                val tiffColour = stringResource(R.string.os_feature_convert_impl_archival_format_tiff_colour)
                val tiffBilevel = stringResource(R.string.os_feature_convert_impl_archival_format_tiff_bilevel)
                ChoiceRow(
                    listOf(
                        png to ArchivalFormat.PNG,
                        tiffColour to ArchivalFormat.TIFF_LZW,
                        tiffBilevel to ArchivalFormat.TIFF_G4,
                    ),
                    selected = options.format,
                    enabled = !working,
                ) { onAction(ArchivalImagesAction.SetFormat(it)) }
                Text(
                    text = stringResource(
                        when (options.format) {
                            ArchivalFormat.PNG -> R.string.os_feature_convert_impl_archival_note_png
                            ArchivalFormat.TIFF_LZW -> R.string.os_feature_convert_impl_archival_note_tiff_colour
                            ArchivalFormat.TIFF_G4 -> R.string.os_feature_convert_impl_archival_note_tiff_bilevel
                        },
                    ),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            OptionGroup(stringResource(R.string.os_feature_convert_impl_pdf_section_dpi)) {
                ChoiceRow(
                    ArchivalOptions.DPI_CHOICES.map { dpi ->
                        stringResource(R.string.os_feature_convert_impl_pdf_dpi_value, dpi) to dpi
                    },
                    selected = options.dpi,
                    enabled = !working,
                ) { onAction(ArchivalImagesAction.SetDpi(it)) }
            }

            OptionGroup(stringResource(R.string.os_feature_convert_impl_pdf_pages_label)) {
                OutlinedTextField(
                    value = state.pagesText,
                    onValueChange = { onAction(ArchivalImagesAction.SetPages(it)) },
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
                ConvertPhase.Working -> StatusLine(
                    stringResource(
                        R.string.os_feature_convert_impl_pdf_saving,
                        state.progressDone,
                        state.progressTotal,
                    ),
                )

                ConvertPhase.Done -> StatusLine(
                    if (options.format == ArchivalFormat.PNG) {
                        pluralStringResource(R.plurals.os_feature_convert_impl_archival_saved_png, state.saved, state.saved)
                    } else {
                        pluralStringResource(R.plurals.os_feature_convert_impl_archival_saved_tiff, state.saved, state.saved)
                    },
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
                        onAction(ArchivalImagesAction.Reset)
                        onBack()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (options.format == ArchivalFormat.PNG) {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_convert_impl_archival_save_png),
                    onClick = { folderPicker.launch(null) },
                    enabled = hasSource && state.pagesValid && !working,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_convert_impl_archival_save_tiff),
                    onClick = { tiffSaver.launch("${stemOf(state.source?.displayName, defaultStem)}.tif") },
                    enabled = hasSource && state.pagesValid && !working,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
