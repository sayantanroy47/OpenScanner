// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (cell in row) {
                        OsChip(
                            text = pageLabel(cell),
                            onClick = { viewModel.onAction(PageWorkbenchAction.ToggleSelect(cell.key)) },
                            selected = cell.key in state.selected,
                        )
                    }
                }
            }
            item { RangeRow(state, viewModel::onAction) }
            item { WorkbenchTabRow(state.tab, viewModel::onAction) }
            when (state.tab) {
                WorkbenchTab.ORDER -> orderTab(state, viewModel::onAction)
                WorkbenchTab.STAMPS -> stampsTab(state, viewModel::onAction)
                WorkbenchTab.LAYOUT -> layoutTab(state, viewModel::onAction)
                WorkbenchTab.SCAN -> scanTab(state, viewModel::onAction, onSaveZip = { zipSaver.launch("pages-images.zip") })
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
                        stringResource(R.string.os_feature_pagetools_impl_workbench_pages, file.pageCount),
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
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_pages, state.pages.size),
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
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
    if (state.busy) PdfIntro(stringResource(R.string.os_feature_pagetools_impl_busy))
}
