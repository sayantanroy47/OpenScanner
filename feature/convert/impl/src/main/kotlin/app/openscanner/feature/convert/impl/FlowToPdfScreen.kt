// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.domain.convert.ImagePageSize
import app.openscanner.core.navigation.FlowKind
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.rememberWorkbenchSheetState
import app.openscanner.engine.flow.FlowLayout
import app.openscanner.engine.flow.FlowMargin
import app.openscanner.engine.flow.FlowPaper

/**
 * A text, book or comic to PDF, wired to its ViewModel, on the workbench (R.14b).
 *
 * The kind is the tool that opened the screen. A file is the one the person chose, or the file "Convert a file" picked ([pickedUri]).
 * A web page takes an address instead of a file: its address is the first decision on the sheet.
 */
@Composable
fun FlowToPdfScreen(
    kind: FlowKind,
    onBack: () -> Unit,
    pickedUri: String? = null,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<FlowToPdfViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(kind) { viewModel.onAction(FlowToPdfAction.Open(kind)) }
    OpenedWithFile(uri = remember(pickedUri) { pickedUri?.let(Uri::parse) }) { uri ->
        viewModel.onAction(FlowToPdfAction.Picked(uri))
    }
    FlowToPdfContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}

/** The screen with its state given: the file or address on the desk, the paper and margins, the text size under Advanced. */
@Composable
fun FlowToPdfContent(
    state: FlowToPdfUiState,
    onAction: (FlowToPdfAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val kind = state.kind
    val isWeb = kind == FlowKind.WEB
    val isComic = kind == FlowKind.COMIC
    val working = state.phase == ConvertPhase.Working
    val source = state.source
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onAction(FlowToPdfAction.Picked(uri))
    }
    val mimes = remember(kind) { mimeTypesOf(kind) }
    val startCreate: () -> Unit = { onAction(FlowToPdfAction.Create) }
    val layout = state.layout

    OsWorkbench(
        title = stringResource(titleOf(kind)),
        meta = stringResource(subtitleOf(kind)),
        onBack = onBack,
        primaryLabel = stringResource(R.string.os_feature_convert_impl_flow_create),
        onPrimary = startCreate,
        primaryEnabled = state.canCreate && !working,
        page = {
            when {
                isWeb -> ConvertDeskPage(
                    title = state.url.ifBlank { stringResource(R.string.os_feature_convert_impl_flow_address_hint) },
                )

                source == null -> ConvertDeskPage(title = stringResource(chooseOf(kind)))

                else -> ConvertDeskPage(title = source.displayName)
            }
        },
        options = {
            if (isWeb) {
                OsTextField(
                    value = state.url,
                    onValueChange = { onAction(FlowToPdfAction.SetUrl(it)) },
                    label = stringResource(R.string.os_feature_convert_impl_flow_address_label),
                    enabled = !working,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (isComic) {
                ConvertLabel(stringResource(R.string.os_feature_convert_impl_images_section_size))
                ConvertChoices(
                    choices = listOf(
                        stringResource(R.string.os_feature_convert_impl_size_original) to ImagePageSize.ORIGINAL,
                        stringResource(R.string.os_feature_convert_impl_size_a4) to ImagePageSize.A4,
                        stringResource(R.string.os_feature_convert_impl_size_letter) to ImagePageSize.LETTER,
                    ),
                    selected = state.comicPageSize,
                    enabled = !working,
                    onPick = { onAction(FlowToPdfAction.SetComicPageSize(it)) },
                )
            } else {
                ConvertLabel(stringResource(R.string.os_feature_convert_impl_flow_section_paper))
                ConvertChoices(
                    choices = listOf(
                        stringResource(R.string.os_feature_convert_impl_size_a4) to FlowPaper.A4,
                        stringResource(R.string.os_feature_convert_impl_size_letter) to FlowPaper.LETTER,
                    ),
                    selected = layout.paper,
                    enabled = !working,
                    onPick = { onAction(FlowToPdfAction.SetPaper(it)) },
                )
                ConvertLabel(stringResource(R.string.os_feature_convert_impl_flow_section_margin))
                ConvertChoices(
                    choices = listOf(
                        stringResource(R.string.os_feature_convert_impl_flow_margin_narrow) to FlowMargin.NARROW,
                        stringResource(R.string.os_feature_convert_impl_flow_margin_normal) to FlowMargin.NORMAL,
                        stringResource(R.string.os_feature_convert_impl_flow_margin_wide) to FlowMargin.WIDE,
                    ),
                    selected = layout.margin,
                    enabled = !working,
                    onPick = { onAction(FlowToPdfAction.SetMargin(it)) },
                )
            }
        },
        job = convertJob(
            phase = state.phase,
            workingTitle = stringResource(R.string.os_feature_convert_impl_flow_working),
            doneTitle = stringResource(R.string.os_feature_convert_impl_flow_done_title),
            doneWhere = listOfNotNull(
                stringResource(R.string.os_feature_convert_impl_flow_done_where),
                // Pictures on other sites are not fetched, so the person is told how many were left out (A5-013).
                state.picturesSkipped.takeIf { it > 0 }?.let {
                    pluralStringResource(R.plurals.os_feature_convert_impl_flow_skipped, it, it)
                },
            ).joinToString(" "),
            fraction = 0f,
            count = null,
            onStop = { onAction(FlowToPdfAction.Stop) },
            nextLabel = stringResource(R.string.os_feature_convert_impl_done_back),
            onNext = {
                onAction(FlowToPdfAction.Reset)
                onBack()
            },
            onTryAgain = startCreate,
        ),
        sheetState = rememberWorkbenchSheetState(),
        advancedInside = if (isComic) emptyList() else listOf(stringResource(R.string.os_feature_convert_impl_flow_advanced_text_size)),
        advanced = if (isComic) {
            null
        } else {
            {
                ConvertLabel(stringResource(R.string.os_feature_convert_impl_flow_section_text_size))
                ConvertChoices(
                    choices = FlowLayout.FONT_SIZE_CHOICES.map { size ->
                        stringResource(R.string.os_feature_convert_impl_flow_size_value, size.toInt()) to size
                    },
                    selected = layout.fontSizePt,
                    enabled = !working,
                    onPick = { onAction(FlowToPdfAction.SetFontSize(it)) },
                )
            }
        },
        belowPage = if (isWeb) {
            null
        } else {
            {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
                ) {
                    OsSecondaryButton(
                        text = stringResource(
                            if (source == null) chooseOf(kind) else R.string.os_feature_convert_impl_pdf_change,
                        ),
                        onClick = { pdfPicker.launch(mimes) },
                        enabled = !working,
                        icon = OsIcons.Page,
                    )
                }
            }
        },
        modifier = modifier,
    )
}

/** The screen's title for [kind], the tool's own name. */
internal fun titleOf(kind: FlowKind): Int = when (kind) {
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

/** The one line under the title for [kind]. */
internal fun subtitleOf(kind: FlowKind): Int = when (kind) {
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

/** The button that picks the file for [kind]. */
internal fun chooseOf(kind: FlowKind): Int = when (kind) {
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
internal fun mimeTypesOf(kind: FlowKind): Array<String> = when (kind) {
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
