// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import app.openscanner.core.domain.pdf.workbench.PageKind
import app.openscanner.core.domain.pdf.workbench.StampFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel
import app.openscanner.engine.pdf.PdfOpenResult
import java.io.OutputStream

/**
 * The page workbench (phase 5.1): one grid of pages from several PDFs, with the order, stamp, layout and scan tools on tabs.
 *
 * [initialDocumentId] puts a document in the grid when the workbench opens from it, and [initialTab] opens the tab its tool is listed under.
 */
@Composable
fun PageWorkbenchScreen(
    initialDocumentId: DocumentId?,
    initialTab: String?,
    onBack: () -> Unit,
    onOpenDocument: (String) -> Unit,
) {
    val viewModel = osViewModel<PageWorkbenchViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(initialDocumentId, initialTab) {
        viewModel.onAction(PageWorkbenchAction.Start(initialDocumentId, initialTab))
    }
    val zipSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val output: OutputStream? = uri?.let { context.contentResolver.openOutputStream(it) }
        if (output != null) viewModel.onAction(PageWorkbenchAction.ExtractImages(output))
    }
    val scope = rememberCoroutineScope()
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val image = withContext(Dispatchers.IO) { WatermarkImages.load(context, uri) }
                if (image != null) viewModel.onAction(PageWorkbenchAction.SetWatermarkImage(image))
            }
        }
    }
    val closeLabel = stringResource(R.string.os_feature_pagetools_impl_cd_close)

    OsScreen(
        title = stringResource(R.string.os_feature_pagetools_impl_workbench_title),
        trailing = { OsIconButton(icon = OsIcons.Close, contentDescription = closeLabel, onClick = onBack) },
    ) { contentModifier ->
        LazyColumn(contentModifier.fillMaxSize()) {
            item { PdfIntro(stringResource(R.string.os_feature_pagetools_impl_workbench_intro)) }
            item { FilesSection(state, viewModel::onAction) }
            state.pendingUnlock?.let { id ->
                item {
                    PasswordGate(
                        status = if (state.wrongPassword) OrganizeStatus.WRONG_PASSWORD else OrganizeStatus.PASSWORD_REQUIRED,
                        onOpen = { viewModel.onAction(PageWorkbenchAction.Unlock(id, it)) },
                    )
                }
            }
            item { GridHeader(state, viewModel::onAction) }
            items(state.pages.chunked(GRID_COLUMNS), key = { row -> row.first().key }) { row ->
                // A cell that does not fit goes to the next line; in a Row a long title ("Merged document 3") was crushed into what
                // width was left and broke a letter a line.
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (cell in row) {
                        OsChip(
                            text = pageLabel(cell),
                            onClick = {
                                viewModel.onAction(
                                    if (state.picked != null) PageWorkbenchAction.DropBefore(cell.key) else PageWorkbenchAction.ToggleSelect(cell.key),
                                )
                            },
                            selected = cell.key in state.selected,
                        )
                    }
                }
            }
            item { RangeRow(state, viewModel::onAction) }
            item { WorkbenchTabRow(state.tab, viewModel::onAction) }
            when (state.tab) {
                WorkbenchTab.ORDER -> {
                    orderTab(state, viewModel::onAction)
                    classifyItems(state, viewModel::onAction)
                }

                WorkbenchTab.STAMPS -> {
                    stampsTab(state, viewModel::onAction)
                    stampExtras(state, viewModel::onAction, onPickImage = { imagePicker.launch("image/*") })
                }

                WorkbenchTab.LAYOUT -> {
                    layoutTab(state, viewModel::onAction)
                    cropItems(state, viewModel::onAction)
                }

                WorkbenchTab.SCAN -> {
                    scanTab(
                        state,
                        viewModel::onAction,
                        // The save dialog makes the file at once, so the one-file rule is checked first: asked across files, it
                        // left an empty ZIP behind with the explanation.
                        onSaveZip = {
                            if (state.targetDocument() != null) {
                                zipSaver.launch("pages-images.zip")
                            } else {
                                viewModel.onAction(PageWorkbenchAction.NeedOneFile)
                            }
                        },
                    )
                    scanExtras(state, viewModel::onAction)
                }
            }
            item { ResultLines(state, onOpenDocument) }
            if (state.files.size == 1) {
                item {
                    ChipRow {
                        OsChip(
                            text = stringResource(R.string.os_feature_pagetools_impl_workbench_replace),
                            onClick = { viewModel.onAction(PageWorkbenchAction.SetReplaceInPlace(!state.replaceInPlace)) },
                            selected = state.replaceInPlace,
                        )
                    }
                }
            }
            item {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_pagetools_impl_workbench_run),
                    onClick = { viewModel.onAction(PageWorkbenchAction.Run) },
                    enabled = !state.busy && state.pages.isNotEmpty(),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
                )
            }
        }
    }
}

private const val GRID_COLUMNS = 3

/** The label of one grid tile: its file's title and page number (1-based), or "blank", with its part or turn shown. */
@Composable
private fun pageLabel(cell: WorkbenchCell): String {
    val blank = stringResource(R.string.os_feature_pagetools_impl_workbench_blank_page)
    if (cell.documentId == null) return blank
    val part = cell.part?.let { " ${it.column + 1}.${it.row + 1}" }.orEmpty()
    return "${cell.title.ifEmpty { stringResource(R.string.os_feature_pagetools_impl_workbench_untitled) }} ${cell.pageIndex + 1}$part"
}

@Composable
private fun FilesSection(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.library, key = { it.id.value }) { document ->
                OsChip(
                    text = document.title.ifEmpty { stringResource(R.string.os_feature_pagetools_impl_workbench_untitled) },
                    onClick = { onAction(PageWorkbenchAction.AddFile(document.id)) },
                    selected = state.files.any { it.documentId == document.id },
                )
            }
        }
        if (state.files.isEmpty()) {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_workbench_no_files),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        for (file in state.files) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(
                    text = "${file.title.ifEmpty { stringResource(R.string.os_feature_pagetools_impl_workbench_untitled) }}, " +
                        pluralStringResource(R.plurals.os_feature_pagetools_impl_workbench_pages, file.pageCount, file.pageCount),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                OsIconButton(
                    icon = OsIcons.Close,
                    contentDescription = stringResource(R.string.os_feature_pagetools_impl_workbench_remove_file),
                    onClick = { onAction(PageWorkbenchAction.RemoveFile(file.documentId)) },
                )
            }
        }
    }
}

@Composable
private fun GridHeader(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Text(
            text = pluralStringResource(R.plurals.os_feature_pagetools_impl_workbench_pages, state.pages.size, state.pages.size),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        if (state.selected.isNotEmpty()) {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_workbench_selected, state.selected.size),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
            OsChip(
                text = stringResource(R.string.os_feature_pagetools_impl_workbench_clear),
                onClick = { onAction(PageWorkbenchAction.ClearSelection) },
                selected = false,
            )
        }
        OsChip(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_undo),
            onClick = { onAction(PageWorkbenchAction.Undo) },
            selected = false,
        )
        OsChip(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_redo),
            onClick = { onAction(PageWorkbenchAction.Redo) },
            selected = false,
        )
    }
}

@Composable
private fun RangeRow(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        PdfTextField(
            value = state.rangeText,
            onValueChange = { onAction(PageWorkbenchAction.SelectRange(it)) },
            label = stringResource(R.string.os_feature_pagetools_impl_workbench_range_label),
        )
    }
}

@Composable
private fun WorkbenchTabRow(tab: WorkbenchTab, onAction: (PageWorkbenchAction) -> Unit) {
    LazyRow(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(WorkbenchTab.entries, key = { it.name }) { option ->
            OsChip(
                text = stringResource(tabLabel(option)),
                onClick = { onAction(PageWorkbenchAction.SetTab(option)) },
                selected = tab == option,
            )
        }
    }
}

private fun tabLabel(tab: WorkbenchTab): Int = when (tab) {
    WorkbenchTab.ORDER -> R.string.os_feature_pagetools_impl_workbench_tab_order
    WorkbenchTab.STAMPS -> R.string.os_feature_pagetools_impl_workbench_tab_stamps
    WorkbenchTab.LAYOUT -> R.string.os_feature_pagetools_impl_workbench_tab_layout
    WorkbenchTab.SCAN -> R.string.os_feature_pagetools_impl_workbench_tab_scan
}

/** The order tab: reverse, sort, split and interleave the grid, and move or rotate the one page selected. */
private fun androidx.compose.foundation.lazy.LazyListScope.orderTab(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    item {
        ChipRow {
            OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_reverse), onClick = { onAction(PageWorkbenchAction.Reverse) }, selected = false)
            OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_sort), onClick = { onAction(PageWorkbenchAction.SortByOrigin) }, selected = false)
            OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_halves), onClick = { onAction(PageWorkbenchAction.Split(2, 1, rightToLeft = false)) }, selected = false)
            OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_grid), onClick = { onAction(PageWorkbenchAction.Split(2, 2, rightToLeft = false)) }, selected = false)
        }
    }
    val firstTwo = state.files.map { it.documentId }.take(2)
    if (firstTwo.size == 2) {
        item {
            ChipRow {
                OsChip(
                    text = stringResource(R.string.os_feature_pagetools_impl_workbench_interleave),
                    onClick = { onAction(PageWorkbenchAction.Interleave(firstTwo[0], firstTwo[1], reverseSecond = false)) },
                    selected = false,
                )
                OsChip(
                    text = stringResource(R.string.os_feature_pagetools_impl_workbench_reverse_backs),
                    onClick = { onAction(PageWorkbenchAction.Interleave(firstTwo[0], firstTwo[1], reverseSecond = true)) },
                    selected = false,
                )
            }
        }
    }
    val single = state.selected.singleOrNull()
    if (single != null) {
        item {
            ChipRow {
                OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_earlier), onClick = { onAction(PageWorkbenchAction.MovePage(single, -1)) }, selected = false)
                OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_later), onClick = { onAction(PageWorkbenchAction.MovePage(single, 1)) }, selected = false)
                OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_rotate), onClick = { onAction(PageWorkbenchAction.RotatePage(single, 1)) }, selected = false)
                OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_remove_page), onClick = { onAction(PageWorkbenchAction.RemovePage(single)) }, selected = false)
            }
        }
    }
}

/** The stamps tab: header and footer text, Bates and exhibit numbers, and a text watermark. */
private fun androidx.compose.foundation.lazy.LazyListScope.stampsTab(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    val form = state.stamps
    item {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
            PdfTextField(value = form.headerText, onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(headerText = it))) }, label = stringResource(R.string.os_feature_pagetools_impl_workbench_header))
            PdfTextField(value = form.footerText, onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(footerText = it))) }, label = stringResource(R.string.os_feature_pagetools_impl_workbench_footer))
            ChipRow {
                OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_bates), onClick = { onAction(PageWorkbenchAction.EditStamps(form.copy(batesOn = !form.batesOn))) }, selected = form.batesOn)
                OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_exhibit), onClick = { onAction(PageWorkbenchAction.EditStamps(form.copy(exhibitOn = !form.exhibitOn))) }, selected = form.exhibitOn)
            }
            if (form.batesOn) {
                PdfTextField(value = form.batesPrefix, onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(batesPrefix = it))) }, label = stringResource(R.string.os_feature_pagetools_impl_workbench_bates_prefix))
                PdfTextField(value = form.batesStart, onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(batesStart = it))) }, label = stringResource(R.string.os_feature_pagetools_impl_workbench_bates_start))
                PdfTextField(value = form.batesDigits, onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(batesDigits = it))) }, label = stringResource(R.string.os_feature_pagetools_impl_workbench_bates_digits))
            }
            if (form.exhibitOn) {
                PdfTextField(value = form.exhibitPrefix, onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(exhibitPrefix = it))) }, label = stringResource(R.string.os_feature_pagetools_impl_workbench_exhibit_prefix))
            }
            PdfTextField(value = form.watermarkText, onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(watermarkText = it))) }, label = stringResource(R.string.os_feature_pagetools_impl_workbench_watermark))
            if (form.watermarkText.isNotBlank()) {
                PdfTextField(value = form.watermarkOpacity, onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(watermarkOpacity = it))) }, label = stringResource(R.string.os_feature_pagetools_impl_workbench_opacity))
                PdfTextField(value = form.watermarkAngle, onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(watermarkAngle = it))) }, label = stringResource(R.string.os_feature_pagetools_impl_workbench_angle))
                ChipRow {
                    OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_over), onClick = { onAction(PageWorkbenchAction.EditStamps(form.copy(watermarkOverContent = !form.watermarkOverContent))) }, selected = form.watermarkOverContent)
                    OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_tiled), onClick = { onAction(PageWorkbenchAction.EditStamps(form.copy(watermarkTiled = !form.watermarkTiled))) }, selected = form.watermarkTiled)
                }
            }
        }
    }
}

/** The layout tab: one per page, N-up or booklet, and an overlay page from another file. */
private fun androidx.compose.foundation.lazy.LazyListScope.layoutTab(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    val form = state.layout
    item {
        ChipRow {
            OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_layout_pages), onClick = { onAction(PageWorkbenchAction.EditLayout(form.copy(mode = WorkbenchLayoutMode.PAGES))) }, selected = form.mode == WorkbenchLayoutMode.PAGES)
            OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_layout_nup), onClick = { onAction(PageWorkbenchAction.EditLayout(form.copy(mode = WorkbenchLayoutMode.NUP))) }, selected = form.mode == WorkbenchLayoutMode.NUP)
            OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_layout_booklet), onClick = { onAction(PageWorkbenchAction.EditLayout(form.copy(mode = WorkbenchLayoutMode.BOOKLET))) }, selected = form.mode == WorkbenchLayoutMode.BOOKLET)
        }
    }
    when (form.mode) {
        WorkbenchLayoutMode.PAGES -> item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                Text(
                    text = stringResource(R.string.os_feature_pagetools_impl_workbench_overlay),
                    style = MaterialTheme.typography.bodySmall,
                    color = OsTheme.colors.inkMuted,
                )
                ChipRow {
                    OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_overlay_none), onClick = { onAction(PageWorkbenchAction.EditLayout(form.copy(overlayDocumentId = null))) }, selected = form.overlayDocumentId == null)
                    for (file in state.files) {
                        OsChip(
                            text = file.title.ifEmpty { stringResource(R.string.os_feature_pagetools_impl_workbench_untitled) },
                            onClick = { onAction(PageWorkbenchAction.EditLayout(form.copy(overlayDocumentId = file.documentId))) },
                            selected = form.overlayDocumentId == file.documentId,
                        )
                    }
                }
                if (form.overlayDocumentId != null) {
                    PdfTextField(value = form.overlayPage, onValueChange = { onAction(PageWorkbenchAction.EditLayout(form.copy(overlayPage = it))) }, label = stringResource(R.string.os_feature_pagetools_impl_workbench_overlay_page))
                    OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_underneath), onClick = { onAction(PageWorkbenchAction.EditLayout(form.copy(overlayUnderneath = !form.overlayUnderneath))) }, selected = form.overlayUnderneath)
                }
            }
        }

        WorkbenchLayoutMode.NUP -> item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                PdfTextField(value = form.columns, onValueChange = { onAction(PageWorkbenchAction.EditLayout(form.copy(columns = it))) }, label = stringResource(R.string.os_feature_pagetools_impl_workbench_columns))
                PdfTextField(value = form.rows, onValueChange = { onAction(PageWorkbenchAction.EditLayout(form.copy(rows = it))) }, label = stringResource(R.string.os_feature_pagetools_impl_workbench_rows))
            }
        }

        WorkbenchLayoutMode.BOOKLET -> item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                PdfTextField(value = form.pagesPerSignature, onValueChange = { onAction(PageWorkbenchAction.EditLayout(form.copy(pagesPerSignature = it))) }, label = stringResource(R.string.os_feature_pagetools_impl_workbench_signature))
            }
        }
    }
}

/** The scan tab: pictures of the pages, straightened or not, and the images of the pages as a ZIP. */
private fun androidx.compose.foundation.lazy.LazyListScope.scanTab(
    state: PageWorkbenchUiState,
    onAction: (PageWorkbenchAction) -> Unit,
    onSaveZip: () -> Unit,
) {
    val form = state.scan
    item {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
            PdfTextField(value = form.dpi, onValueChange = { onAction(PageWorkbenchAction.EditScan(form.copy(dpi = it))) }, label = stringResource(R.string.os_feature_pagetools_impl_workbench_dpi))
            ChipRow {
                OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_deskew), onClick = { onAction(PageWorkbenchAction.EditScan(form.copy(deskew = !form.deskew))) }, selected = form.deskew)
            }
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_pagetools_impl_workbench_rasterize),
                onClick = { onAction(PageWorkbenchAction.Rasterize) },
                enabled = !state.busy && state.pages.isNotEmpty(),
                modifier = Modifier.padding(vertical = 6.dp).fillMaxWidth(),
            )
            OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_extract), onClick = onSaveZip, selected = false)
        }
    }
}

/** A row of chips that wraps to a new line when it runs out of width. */
@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    // A FlowRow, as its name promises: a Row squeezed the last chips into what width was left, and "2 by 2" broke a letter a line.
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

@Composable
private fun ResultLines(state: PageWorkbenchUiState, onOpenDocument: (String) -> Unit) {
    state.errorKey?.let { PdfErrorLine(it) }
    state.doneCount?.let { count ->
        PdfIntro(stringResource(R.string.os_feature_pagetools_impl_workbench_images_done, count))
    }
    state.resultDocumentId?.let { id ->
        PdfIntro(stringResource(R.string.os_feature_pagetools_impl_workbench_result))
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_done),
            onClick = { onOpenDocument(id) },
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp).fillMaxWidth(),
        )
    }
    if (state.resultDocumentIds.isNotEmpty()) {
        PdfIntro(pluralStringResource(R.plurals.os_feature_pagetools_impl_workbench_documents_made, state.resultDocumentIds.size, state.resultDocumentIds.size))
    }
    if (state.busy) PdfIntro(stringResource(R.string.os_feature_pagetools_impl_busy))
}

/** The blank and separator controls, and the move of a page to another place in the grid (FR-PDF-009, 011). */
private fun androidx.compose.foundation.lazy.LazyListScope.classifyItems(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    item {
        ChipRow {
            OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_find_blanks), onClick = { onAction(PageWorkbenchAction.Classify(detectSeparators = false)) }, selected = false)
            OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_find_separators), onClick = { onAction(PageWorkbenchAction.Classify(detectSeparators = true)) }, selected = false)
        }
    }
    item {
        ChipRow {
            OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_remove_blanks), onClick = { onAction(PageWorkbenchAction.RemoveBlankPages) }, selected = false)
            OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_split_blanks), onClick = { onAction(PageWorkbenchAction.SplitAtBreaks(PageKind.BLANK, keepSeparator = false)) }, selected = false)
            OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_split_separators), onClick = { onAction(PageWorkbenchAction.SplitAtBreaks(PageKind.SEPARATOR, keepSeparator = true)) }, selected = false)
        }
    }
    item {
        val single = state.selected.singleOrNull()
        ChipRow {
            if (state.picked != null) {
                OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_cancel_move), onClick = { onAction(PageWorkbenchAction.CancelPick) }, selected = true)
            } else if (single != null) {
                OsChip(text = stringResource(R.string.os_feature_pagetools_impl_workbench_pick), onClick = { onAction(PageWorkbenchAction.PickUp(single)) }, selected = false)
            }
        }
        if (state.picked != null) {
            PdfIntro(stringResource(R.string.os_feature_pagetools_impl_workbench_drop_here))
        }
    }
}

/** The font, margin, numbering and image watermark of the stamps (FR-PDF-006, 013, 014). */
private fun androidx.compose.foundation.lazy.LazyListScope.stampExtras(
    state: PageWorkbenchUiState,
    onAction: (PageWorkbenchAction) -> Unit,
    onPickImage: () -> Unit,
) {
    val form = state.stamps
    item {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_workbench_font),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
            ChipRow {
                for (font in StampFont.entries) {
                    OsChip(
                        text = stringResource(fontLabel(font)),
                        onClick = { onAction(PageWorkbenchAction.EditStamps(form.copy(font = font))) },
                        selected = form.font == font,
                    )
                }
            }
            PdfTextField(
                value = form.marginText,
                onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(marginText = it))) },
                label = stringResource(R.string.os_feature_pagetools_impl_workbench_margin),
            )
            if (form.exhibitOn) {
                ChipRow {
                    OsChip(
                        text = stringResource(R.string.os_feature_pagetools_impl_workbench_exhibit_numbers),
                        onClick = { onAction(PageWorkbenchAction.EditStamps(form.copy(exhibitNumbers = !form.exhibitNumbers))) },
                        selected = form.exhibitNumbers,
                    )
                }
            }
            ChipRow {
                OsChip(
                    text = stringResource(R.string.os_feature_pagetools_impl_workbench_image_watermark),
                    onClick = onPickImage,
                    selected = state.watermarkImage != null,
                )
                if (state.watermarkImage != null) {
                    OsChip(
                        text = stringResource(R.string.os_feature_pagetools_impl_workbench_image_clear),
                        onClick = { onAction(PageWorkbenchAction.SetWatermarkImage(null)) },
                        selected = false,
                    )
                }
            }
            if (state.watermarkImage != null) {
                PdfTextField(
                    value = form.watermarkImageWidth,
                    onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(watermarkImageWidth = it))) },
                    label = stringResource(R.string.os_feature_pagetools_impl_workbench_image_width),
                )
            }
        }
    }
}

/** The free crop margins (FR-PDF-015): points taken off each edge of every page. */
private fun androidx.compose.foundation.lazy.LazyListScope.cropItems(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    val form = state.crop
    item {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_workbench_crop),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
            PdfTextField(
                value = form.left,
                onValueChange = { onAction(PageWorkbenchAction.EditCrop(form.copy(left = it))) },
                label = stringResource(R.string.os_feature_pagetools_impl_workbench_crop_left),
            )
            PdfTextField(
                value = form.bottom,
                onValueChange = { onAction(PageWorkbenchAction.EditCrop(form.copy(bottom = it))) },
                label = stringResource(R.string.os_feature_pagetools_impl_workbench_crop_bottom),
            )
            PdfTextField(
                value = form.right,
                onValueChange = { onAction(PageWorkbenchAction.EditCrop(form.copy(right = it))) },
                label = stringResource(R.string.os_feature_pagetools_impl_workbench_crop_right),
            )
            PdfTextField(
                value = form.top,
                onValueChange = { onAction(PageWorkbenchAction.EditCrop(form.copy(top = it))) },
                label = stringResource(R.string.os_feature_pagetools_impl_workbench_crop_top),
            )
        }
    }
}

/** The text layer switch of the scan, and the removal of images (FR-PDF-016, 017). */
private fun androidx.compose.foundation.lazy.LazyListScope.scanExtras(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    val form = state.scan
    item {
        ChipRow {
            OsChip(
                text = stringResource(R.string.os_feature_pagetools_impl_workbench_ocr),
                onClick = { onAction(PageWorkbenchAction.EditScan(form.copy(ocr = !form.ocr))) },
                selected = form.ocr,
            )
        }
    }
    item {
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_remove_images),
            onClick = { onAction(PageWorkbenchAction.RemoveImages) },
            enabled = !state.busy && state.pages.isNotEmpty(),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp).fillMaxWidth(),
        )
    }
}

private fun fontLabel(font: StampFont): Int = when (font) {
    StampFont.HELVETICA -> R.string.os_feature_pagetools_impl_workbench_font_helvetica
    StampFont.TIMES -> R.string.os_feature_pagetools_impl_workbench_font_times
    StampFont.COURIER -> R.string.os_feature_pagetools_impl_workbench_font_courier
}
