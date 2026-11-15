// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.table

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.engine.ocr.table.Table
import app.openscanner.feature.document.impl.R

/**
 * A page's table, as cells to read and correct (M1 1.22-02, FR-OCR-007).
 *
 * The grid scrolls both ways. Tap a cell to select it and **Edit** to type its text; the toolbar adds a row or a column after
 * the selected cell, or takes its row or column out, which is how a structure that was read wrongly is put right; **Read again**
 * starts over from the page. The top says whether the structure came from drawn lines (exact) or from the layout of the words
 * (inferred, and worth a look). Sharing the table as a spreadsheet or as CSV is the share sheet's.
 */
@Composable
fun TableScreen(
    documentId: DocumentId,
    pageId: PageId,
    onBack: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<TableViewModel>(
        key = "table-${pageId.value}",
        extras = tableExtras(documentId, pageId),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    TableContent(state, viewModel::onAction, onBack, onShare, modifier)
}

@Composable
internal fun TableContent(
    state: TableUiState,
    onAction: (TableAction) -> Unit,
    onBack: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Read again replaces the person's corrections, so when there are any it asks first.
    var confirmReread by remember { mutableStateOf(false) }
    OsScreen(
        // Pads its own bottom (see its navigationBarsPadding), so the frame does not add the bar again.
        padNavigationBar = false,
        title = stringResource(R.string.os_feature_document_impl_table_title),
        subtitle = state.table?.let {
            stringResource(
                if (it.ruled) {
                    R.string.os_feature_document_impl_table_ruled
                } else {
                    R.string.os_feature_document_impl_table_inferred
                },
            )
        },
        modifier = modifier,
        trailing = {
            if (state.table != null) {
                OsIconButton(
                    icon = OsIcons.Share,
                    contentDescription = stringResource(R.string.os_feature_document_impl_table_share),
                    onClick = onShare,
                )
            }
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_close),
                onClick = onBack,
            )
        },
    ) { contentModifier ->
        Box(contentModifier.fillMaxSize()) {
            if (confirmReread) {
                ConfirmSheet(
                    title = stringResource(R.string.os_feature_document_impl_table_reread_title),
                    consequence = stringResource(R.string.os_feature_document_impl_table_reread_body),
                    confirmLabel = stringResource(R.string.os_feature_document_impl_table_read_again),
                    onConfirm = {
                        confirmReread = false
                        onAction(TableAction.ReadAgain)
                    },
                    onDismiss = { confirmReread = false },
                )
            }
            val table = state.table
            when {
                state.loading || state.reading -> {
                    CircularProgressIndicator(Modifier.align(Alignment.Center), color = OsTheme.colors.accent)
                }

                table == null -> {
                    Column(
                        Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (state.readFailed) {
                                    R.string.os_feature_document_impl_table_read_failed
                                } else {
                                    R.string.os_feature_document_impl_table_empty
                                },
                            ),
                            color = OsTheme.colors.inkMuted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OsTextButton(
                            text = stringResource(R.string.os_feature_document_impl_table_read_again),
                            onClick = { onAction(TableAction.ReadAgain) },
                        )
                    }
                }

                else -> {
                    Column(Modifier.fillMaxSize()) {
                        if (state.tables.size > 1) TablePicker(state, onAction)
                        Toolbar(
                            onAction = onAction,
                            undoable = state.undoable,
                            onReadAgain = {
                                if (state.userEdited) confirmReread = true else onAction(TableAction.ReadAgain)
                            },
                        )
                        if (state.saveFailed) {
                            Text(
                                text = stringResource(R.string.os_feature_document_impl_table_save_failed),
                                color = OsTheme.colors.error,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                        if (state.rereadEmpty || state.readFailed) {
                            Text(
                                text = stringResource(
                                    if (state.readFailed) {
                                        R.string.os_feature_document_impl_table_reread_failed
                                    } else {
                                        R.string.os_feature_document_impl_table_reread_none
                                    },
                                ),
                                color = if (state.readFailed) OsTheme.colors.error else OsTheme.colors.inkMuted,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                        Grid(table, state, onAction, Modifier.weight(1f))
                    }
                    state.editing?.let { cell ->
                        // Keyed on the cell, so the field shows the text of the cell it is for.
                        key(cell) {
                            CellEditor(
                                initial = table.cellAt(cell.row, cell.column)?.text.orEmpty(),
                                onSave = { onAction(TableAction.SetText(it)) },
                                onCancel = { onAction(TableAction.CloseEdit) },
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Which of the page's tables is shown, when it has several (M1 1.22-01). */
@Composable
private fun TablePicker(state: TableUiState, onAction: (TableAction) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        state.tables.indices.forEach { index ->
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_table_number, index + 1),
                selected = index == state.tableIndex,
                onClick = { onAction(TableAction.ShowTable(index)) },
            )
        }
    }
}

@Composable
private fun Toolbar(onAction: (TableAction) -> Unit, undoable: Boolean, onReadAgain: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OsChip(
            text = stringResource(R.string.os_feature_document_impl_table_edit),
            onClick = { onAction(TableAction.Edit) },
        )
        OsChip(
            text = stringResource(R.string.os_feature_document_impl_table_add_row),
            onClick = { onAction(TableAction.AddRowBelow) },
        )
        OsChip(
            text = stringResource(R.string.os_feature_document_impl_table_add_column),
            onClick = { onAction(TableAction.AddColumnRight) },
        )
        OsChip(
            text = stringResource(R.string.os_feature_document_impl_table_delete_row),
            onClick = { onAction(TableAction.DeleteRow) },
        )
        OsChip(
            text = stringResource(R.string.os_feature_document_impl_table_delete_column),
            onClick = { onAction(TableAction.DeleteColumn) },
        )
        if (undoable) {
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_table_undo),
                onClick = { onAction(TableAction.Undo) },
            )
        }
        OsChip(
            text = stringResource(R.string.os_feature_document_impl_table_read_again),
            onClick = onReadAgain,
        )
    }
}

@Composable
private fun Grid(table: Table, state: TableUiState, onAction: (TableAction) -> Unit, modifier: Modifier) {
    // Worked out once per table, not on every recomposition (a selection or a keystroke recomposes the whole grid).
    val grid = remember(table) { table.grid() }
    Column(
        modifier
            .fillMaxWidth()
            // The screen does not pad its bottom (padNavigationBar = false), so the grid keeps its last rows above the bar itself.
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        grid.forEachIndexed { r, row ->
            Row {
                row.forEachIndexed { c, text ->
                    // A place inside a merged cell selects (and edits) the merged cell, and is tinted to show it belongs to it.
                    val covered = table.coveredBy(r, c)
                    val selected = state.selected == CellRef(r, c) ||
                        (covered != null && state.selected == CellRef(covered.row, covered.column))
                    val description = stringResource(R.string.os_feature_document_impl_table_cell, r + 1, c + 1, text)
                    Box(
                        Modifier
                            .width(CELL_WIDTH)
                            .heightIn(min = CELL_HEIGHT)
                            .background(
                                when {
                                    selected -> {
                                        OsTheme.colors.accentSoft
                                    }

                                    covered != null ||
                                        table.cellAt(r, c)?.let { it.rowSpan > 1 || it.columnSpan > 1 } == true -> {
                                        OsTheme.colors.field
                                    }

                                    else -> {
                                        OsTheme.colors.surface
                                    }
                                },
                            )
                            .border(
                                BorderStroke(
                                    if (selected) 2.dp else 1.dp,
                                    if (selected) OsTheme.colors.accent else OsTheme.colors.outline,
                                ),
                            )
                            // The selected cell is said as selected, so TalkBack tells the person which cell the toolbar acts on.
                            .semantics {
                                contentDescription = description
                                this.selected = selected
                            }
                            .clickable {
                                onAction(TableAction.Select(CellRef(covered?.row ?: r, covered?.column ?: c)))
                            }
                            .padding(8.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = text,
                            color = OsTheme.colors.ink,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = MAX_LINES,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** One cell's text, to type. */
@Composable
private fun CellEditor(initial: String, onSave: (String) -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val field = rememberTextFieldState(initial)
    Column(
        modifier
            .fillMaxWidth()
            .background(OsTheme.colors.surface, RoundedCornerShape(SHEET_RADIUS))
            .navigationBarsPadding()
            // At the foot of the table: the keyboard must not cover Save while a cell is typed.
            .imePadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.os_feature_document_impl_table_edit_title),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
        )
        OutlinedTextField(
            state = field,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.os_feature_document_impl_table_edit_title)) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OsTextButton(
                text = stringResource(R.string.os_feature_document_impl_viewer_save),
                onClick = { onSave(field.text.toString()) },
            )
            OsTextButton(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_cancel),
                onClick = onCancel,
                color = OsTheme.colors.inkMuted,
            )
        }
    }
}

private fun tableExtras(documentId: DocumentId, pageId: PageId): CreationExtras = MutableCreationExtras().apply {
    set(TableViewModel.DOCUMENT_ID, documentId)
    set(TableViewModel.PAGE_ID, pageId)
}

private val CELL_WIDTH = 132.dp
// 48 dp: a cell is a touch target, and 44 dp was under the minimum.
private val CELL_HEIGHT = 48.dp
private val SHEET_RADIUS = 24.dp
private const val MAX_LINES = 3
