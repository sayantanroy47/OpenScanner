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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import app.openscanner.core.domain.convert.ImagePageSize
import app.openscanner.core.navigation.FlowKind
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.osViewModel
import app.openscanner.engine.flow.FlowLayout
import app.openscanner.engine.flow.FlowMargin
import app.openscanner.engine.flow.FlowPaper

/**
 * The flowed-text and comic tools (FR-CNV-011), wired to their ViewModel. [kind] is the tool that opened the screen; the screen is the
 * same for each kind, and what it asks for follows the kind.
 */
@Composable
fun FlowToPdfScreen(
    kind: FlowKind,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<FlowToPdfViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(kind) { viewModel.onAction(FlowToPdfAction.Open(kind)) }
    FlowToPdfContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}

/** The screen with its state given. */
@Composable
fun FlowToPdfContent(
    state: FlowToPdfUiState,
    onAction: (FlowToPdfAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val kind = state.kind
    val working = state.phase == ConvertPhase.Working
    val done = state.phase == ConvertPhase.Done
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onAction(FlowToPdfAction.Picked(uri))
    }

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
                text = stringResource(titleOf(kind)),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = stringResource(subtitleOf(kind)),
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
            if (kind == FlowKind.WEB) {
                OptionGroup(stringResource(R.string.os_feature_convert_impl_flow_address_label)) {
                    OutlinedTextField(
                        value = state.url,
                        onValueChange = { onAction(FlowToPdfAction.SetUrl(it)) },
                        label = { Text(stringResource(R.string.os_feature_convert_impl_flow_address_label)) },
                        supportingText = { Text(stringResource(R.string.os_feature_convert_impl_flow_address_hint)) },
                        singleLine = true,
                        enabled = !working,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                OsSettingsSectionFrame(
                    title = stringResource(titleOf(kind)),
                    art = PaperCutArt.PAGE,
                ) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        val source = state.source
                        if (source == null) {
                            Text(
                                text = stringResource(chooseOf(kind)),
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
                                if (source == null) chooseOf(kind) else R.string.os_feature_convert_impl_pdf_change,
                            ),
                            onClick = { pdfPicker.launch(mimeTypesOf(kind)) },
                            enabled = !working,
                            icon = OsIcons.Page,
                        )
                    }
                }
            }

            if (kind == FlowKind.COMIC) {
                OptionGroup(stringResource(R.string.os_feature_convert_impl_images_section_size)) {
                    ChoiceRow(
                        listOf(
                            stringResource(R.string.os_feature_convert_impl_size_original) to ImagePageSize.ORIGINAL,
                            stringResource(R.string.os_feature_convert_impl_size_a4) to ImagePageSize.A4,
                            stringResource(R.string.os_feature_convert_impl_size_letter) to ImagePageSize.LETTER,
                        ),
                        selected = state.comicPageSize,
                        enabled = !working,
                    ) { onAction(FlowToPdfAction.SetComicPageSize(it)) }
                }
            } else {
                OptionGroup(stringResource(R.string.os_feature_convert_impl_flow_section_paper)) {
                    ChoiceRow(
                        listOf(
                            stringResource(R.string.os_feature_convert_impl_size_a4) to FlowPaper.A4,
                            stringResource(R.string.os_feature_convert_impl_size_letter) to FlowPaper.LETTER,
                        ),
                        selected = state.layout.paper,
                        enabled = !working,
                    ) { onAction(FlowToPdfAction.SetPaper(it)) }
                }
                OptionGroup(stringResource(R.string.os_feature_convert_impl_flow_section_margin)) {
                    ChoiceRow(
                        listOf(
                            stringResource(R.string.os_feature_convert_impl_flow_margin_narrow) to FlowMargin.NARROW,
                            stringResource(R.string.os_feature_convert_impl_flow_margin_normal) to FlowMargin.NORMAL,
                            stringResource(R.string.os_feature_convert_impl_flow_margin_wide) to FlowMargin.WIDE,
                        ),
                        selected = state.layout.margin,
                        enabled = !working,
                    ) { onAction(FlowToPdfAction.SetMargin(it)) }
                }
                OptionGroup(stringResource(R.string.os_feature_convert_impl_flow_section_text_size)) {
                    ChoiceRow(
                        FlowLayout.FONT_SIZE_CHOICES.map { size ->
                            stringResource(R.string.os_feature_convert_impl_flow_size_value, size.toInt()) to size
                        },
                        selected = state.layout.fontSizePt,
                        enabled = !working,
                    ) { onAction(FlowToPdfAction.SetFontSize(it)) }
                }
            }

            when (val phase = state.phase) {
                ConvertPhase.Working -> StatusLine(stringResource(R.string.os_feature_convert_impl_images_working))

                ConvertPhase.Done -> StatusLine(stringResource(R.string.os_feature_convert_impl_images_queued))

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
                        onAction(FlowToPdfAction.Reset)
                        onBack()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_convert_impl_images_create),
                    onClick = { onAction(FlowToPdfAction.Create) },
                    enabled = state.canCreate && !working,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private fun titleOf(kind: FlowKind): Int = when (kind) {
    FlowKind.PLAIN_TEXT -> R.string.os_feature_convert_impl_tool_text_title
    FlowKind.MARKDOWN -> R.string.os_feature_convert_impl_tool_markdown_title
    FlowKind.HTML -> R.string.os_feature_convert_impl_tool_html_title
    FlowKind.EPUB -> R.string.os_feature_convert_impl_tool_epub_title
    FlowKind.FB2 -> R.string.os_feature_convert_impl_tool_fb2_title
    FlowKind.WEB -> R.string.os_feature_convert_impl_tool_web_title
    FlowKind.COMIC -> R.string.os_feature_convert_impl_tool_comic_title
    FlowKind.MOBI -> R.string.os_feature_convert_impl_tool_mobi_title
    FlowKind.XPS -> R.string.os_feature_convert_impl_tool_xps_title
}

private fun subtitleOf(kind: FlowKind): Int = when (kind) {
    FlowKind.PLAIN_TEXT -> R.string.os_feature_convert_impl_tool_text_subtitle
    FlowKind.MARKDOWN -> R.string.os_feature_convert_impl_tool_markdown_subtitle
    FlowKind.HTML -> R.string.os_feature_convert_impl_tool_html_subtitle
    FlowKind.EPUB -> R.string.os_feature_convert_impl_tool_epub_subtitle
    FlowKind.FB2 -> R.string.os_feature_convert_impl_tool_fb2_subtitle
    FlowKind.WEB -> R.string.os_feature_convert_impl_tool_web_subtitle
    FlowKind.COMIC -> R.string.os_feature_convert_impl_tool_comic_subtitle
    FlowKind.MOBI -> R.string.os_feature_convert_impl_tool_mobi_subtitle
    FlowKind.XPS -> R.string.os_feature_convert_impl_tool_xps_subtitle
}

private fun chooseOf(kind: FlowKind): Int = when (kind) {
    FlowKind.PLAIN_TEXT -> R.string.os_feature_convert_impl_flow_choose_text
    FlowKind.MARKDOWN -> R.string.os_feature_convert_impl_flow_choose_markdown
    FlowKind.HTML -> R.string.os_feature_convert_impl_flow_choose_html
    FlowKind.EPUB -> R.string.os_feature_convert_impl_flow_choose_epub
    FlowKind.FB2 -> R.string.os_feature_convert_impl_flow_choose_fb2
    FlowKind.WEB -> R.string.os_feature_convert_impl_flow_choose_text
    FlowKind.COMIC -> R.string.os_feature_convert_impl_flow_choose_comic
    FlowKind.MOBI -> R.string.os_feature_convert_impl_flow_choose_mobi
    FlowKind.XPS -> R.string.os_feature_convert_impl_flow_choose_xps
}

/** The types the system picker offers for [kind]. A picker that cannot name a type still lets the person choose any file. */
private fun mimeTypesOf(kind: FlowKind): Array<String> = when (kind) {
    FlowKind.PLAIN_TEXT -> arrayOf("text/plain")
    FlowKind.MARKDOWN -> arrayOf("text/markdown", "text/x-markdown", "text/plain")
    FlowKind.HTML -> arrayOf("text/html", "application/xhtml+xml")
    FlowKind.EPUB -> arrayOf("application/epub+zip")
    FlowKind.FB2 -> arrayOf("application/x-fictionbook+xml", "application/x-fictionbook", "application/xml", "text/xml")
    FlowKind.WEB -> arrayOf("text/plain")
    FlowKind.COMIC -> arrayOf("application/vnd.comicbook+zip", "application/x-cbz", "application/zip")
    FlowKind.MOBI -> arrayOf("application/x-mobipocket-ebook", "application/vnd.amazon.ebook", "application/octet-stream")
    FlowKind.XPS -> arrayOf("application/vnd.ms-xpsdocument", "application/oxps", "application/octet-stream")
}
