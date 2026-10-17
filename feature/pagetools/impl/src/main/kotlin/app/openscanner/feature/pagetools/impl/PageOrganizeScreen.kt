// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsContextItem
import app.openscanner.core.ui.OsContextMenu
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.pdf.OutputPage
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel

/**
 * The page organizer (FR-PDF-001): the document's pages in their working order, each with its move, rotate and remove
 * controls. Nothing is written until Save; Undo takes back the last change, and Discard drops them all.
 */
@Composable
fun PageOrganizeScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<PageOrganizeViewModel>(
        key = "pdf-organize-${documentId.value}",
        extras = documentId.asPdfExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val closeLabel = stringResource(R.string.os_feature_pagetools_impl_cd_close)

    OsScreen(
        title = stringResource(R.string.os_feature_pagetools_impl_organize_title),
        subtitle = state.title.ifEmpty { null },
        modifier = modifier,
        trailing = {
            OsIconButton(icon = OsIcons.Close, contentDescription = closeLabel, onClick = onBack)
        },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            when (state.status) {
                OrganizeStatus.LOADING, OrganizeStatus.SAVING -> PdfIntro(stringResource(R.string.os_feature_pagetools_impl_busy))

                OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> PasswordGate(
                    status = state.status,
                    onOpen = { viewModel.onAction(PageOrganizeAction.Unlock(it)) },
                )

                OrganizeStatus.FAILED -> PdfErrorLine(state.errorKey.orEmpty())

                OrganizeStatus.READY -> {
                    PdfIntro(stringResource(R.string.os_feature_pagetools_impl_organize_intro))
                    if (state.pickerAfter != null) {
                        InsertPicker(
                            documents = state.library,
                            onPick = { viewModel.onAction(PageOrganizeAction.InsertFrom(it)) },
                            onClose = { viewModel.onAction(PageOrganizeAction.ClosePicker) },
                        )
                    }
                    // Rows are keyed by position, not by page: a document can hold the same page twice, and a key must be unique.
                    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                        itemsIndexed(state.pages) { position, page ->
                            PageRow(
                                position = position,
                                page = page,
                                count = state.pages.size,
                                selected = position in state.selected,
                                onAction = viewModel::onAction,
                            )
                        }
                    }
                    ActionBar(
                        dirty = state.dirty,
                        undoSteps = state.undoSteps,
                        selectedCount = state.selected.size,
                        extractedId = state.extractedDocumentId,
                        onAction = viewModel::onAction,
                    )
                }
            }
            state.errorKey?.takeIf { state.status != OrganizeStatus.FAILED }?.let { PdfErrorLine(it) }
            if (state.justSaved) PdfIntro(stringResource(R.string.os_feature_pagetools_impl_organize_saved))
        }
    }
}

/**
 * Turns an accumulated vertical drag into whole-row steps for the page organizer's drag reorder. Pure, so the arithmetic is
 * tested without a gesture. A positive result moves down, a negative one up; the part of the drag short of a full row is kept
 * by the caller for the next event.
 */
internal object DragReorder {
    fun steps(accumulated: Float, rowHeight: Float): Int = (accumulated / rowHeight).toInt()

    /** The drag left over once [steps] rows have been moved. */
    fun remainder(accumulated: Float, rowHeight: Float, steps: Int): Float = accumulated - steps * rowHeight
}

/** The distance a page must be dragged to move one place: the height of a row. */
private val ROW_STEP = 64.dp

/** One page of the working order, with its controls. A control that cannot act is disabled, not hidden, so the row keeps its shape. */
@Composable
private fun PageRow(
    position: Int,
    page: OutputPage,
    count: Int,
    selected: Boolean,
    onAction: (PageOrganizeAction) -> Unit,
) {
    val rowStep = with(LocalDensity.current) { ROW_STEP.toPx() }
    val currentPosition = rememberUpdatedState(position)
    val currentCount = rememberUpdatedState(count)
    val currentAction = rememberUpdatedState(onAction)
    var moreOpen by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            // A long press picks the page up; dragging it past a row's height moves it one place, as the move buttons do.
            .pointerInput(Unit) {
                var dragged = 0f
                var index = 0
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        dragged = 0f
                        index = currentPosition.value
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        dragged += amount.y
                        val steps = DragReorder.steps(dragged, rowStep)
                        if (steps != 0) {
                            val direction = if (steps > 0) 1 else -1
                            repeat(kotlin.math.abs(steps)) {
                                val target = index + direction
                                if (target in 0 until currentCount.value) {
                                    currentAction.value(PageOrganizeAction.Move(index, direction))
                                    index = target
                                }
                            }
                            dragged = DragReorder.remainder(dragged, rowStep, steps)
                        }
                    },
                    onDragEnd = { dragged = 0f },
                    onDragCancel = { dragged = 0f },
                )
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_organize_page, position + 1),
                style = MaterialTheme.typography.titleSmall,
                color = OsTheme.colors.ink,
            )
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_organize_from, page.sourceIndex + 1, page.rotation),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
        }
        OsIconButton(
            icon = OsIcons.NudgeLeft,
            contentDescription = stringResource(R.string.os_feature_pagetools_impl_cd_move_earlier),
            enabled = position > 0,
            onClick = { onAction(PageOrganizeAction.Move(position, -1)) },
        )
        OsIconButton(
            icon = OsIcons.NudgeRight,
            contentDescription = stringResource(R.string.os_feature_pagetools_impl_cd_move_later),
            enabled = position < count - 1,
            onClick = { onAction(PageOrganizeAction.Move(position, 1)) },
        )
        OsIconButton(
            icon = OsIcons.Rotate,
            contentDescription = stringResource(R.string.os_feature_pagetools_impl_cd_rotate),
            onClick = { onAction(PageOrganizeAction.Rotate(position, 1)) },
        )
        OsIconButton(
            icon = OsIcons.Delete,
            contentDescription = stringResource(R.string.os_feature_pagetools_impl_cd_remove_page),
            enabled = count > 1,
            onClick = { onAction(PageOrganizeAction.Remove(position)) },
        )
        // The less common page actions, kept out of the row's way: duplicate, blank and inserted pages, and selection for extraction.
        Box {
            OsIconButton(
                icon = OsIcons.More,
                contentDescription = stringResource(R.string.os_feature_pagetools_impl_cd_page_more),
                onClick = { moreOpen = true },
            )
            OsContextMenu(
                offset = if (moreOpen) Offset.Zero else null,
                onDismiss = { moreOpen = false },
                items = listOf(
                    OsContextItem(
                        label = stringResource(R.string.os_feature_pagetools_impl_menu_duplicate),
                        onClick = { onAction(PageOrganizeAction.Duplicate(position)) },
                    ),
                    OsContextItem(
                        label = stringResource(R.string.os_feature_pagetools_impl_menu_insert_blank),
                        onClick = { onAction(PageOrganizeAction.InsertBlank(position)) },
                    ),
                    OsContextItem(
                        label = stringResource(R.string.os_feature_pagetools_impl_menu_insert_document),
                        onClick = { onAction(PageOrganizeAction.OpenPicker(position)) },
                    ),
                    OsContextItem(
                        label = stringResource(
                            if (selected) {
                                R.string.os_feature_pagetools_impl_menu_deselect
                            } else {
                                R.string.os_feature_pagetools_impl_menu_select
                            },
                        ),
                        onClick = { onAction(PageOrganizeAction.ToggleSelect(position)) },
                    ),
                ),
            )
        }
    }
}

/** The library's PDF documents, one tap each, to insert every page of one after the page the picker was opened on. */
@Composable
private fun InsertPicker(
    documents: List<Document>,
    onPick: (DocumentId) -> Unit,
    onClose: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        Text(
            text = stringResource(R.string.os_feature_pagetools_impl_insert_pick),
            style = MaterialTheme.typography.titleSmall,
            color = OsTheme.colors.ink,
        )
        if (documents.isEmpty()) {
            PdfIntro(stringResource(R.string.os_feature_pagetools_impl_merge_none_available))
        }
        documents.forEach { document ->
            OsListRow(title = document.title, onClick = { onPick(document.id) })
        }
        OsTextButton(
            text = stringResource(R.string.os_feature_pagetools_impl_insert_cancel),
            onClick = onClose,
        )
    }
}

/** Undo, Discard and Save, in the order a person reads them: step back, drop everything, or keep it. */
@Composable
private fun ActionBar(
    dirty: Boolean,
    undoSteps: Int,
    selectedCount: Int,
    extractedId: String?,
    onAction: (PageOrganizeAction) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(
            text = stringResource(
                if (dirty) R.string.os_feature_pagetools_impl_organize_unsaved else R.string.os_feature_pagetools_impl_organize_no_changes,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = OsTheme.colors.inkMuted,
        )
        if (extractedId != null) {
            PdfIntro(stringResource(R.string.os_feature_pagetools_impl_organize_extracted))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OsSecondaryButton(
                text = stringResource(R.string.os_feature_pagetools_impl_organize_undo),
                onClick = { onAction(PageOrganizeAction.Undo) },
                enabled = undoSteps > 0,
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_pagetools_impl_organize_discard),
                onClick = { onAction(PageOrganizeAction.Discard) },
                enabled = dirty,
            )
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_pagetools_impl_organize_save),
                onClick = { onAction(PageOrganizeAction.Save) },
                enabled = dirty,
                modifier = Modifier.weight(1f),
            )
        }
        if (selectedCount > 0) {
            OsSecondaryButton(
                text = stringResource(R.string.os_feature_pagetools_impl_organize_extract, selectedCount),
                onClick = { onAction(PageOrganizeAction.ExtractSelected) },
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}
