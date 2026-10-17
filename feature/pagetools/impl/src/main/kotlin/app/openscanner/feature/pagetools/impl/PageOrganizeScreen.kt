// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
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
                    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                        itemsIndexed(state.pages, key = { _, page -> page.sourceIndex }) { position, page ->
                            PageRow(
                                position = position,
                                page = page,
                                count = state.pages.size,
                                onAction = viewModel::onAction,
                            )
                        }
                    }
                    ActionBar(
                        dirty = state.dirty,
                        undoSteps = state.undoSteps,
                        saving = false,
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
    onAction: (PageOrganizeAction) -> Unit,
) {
    val rowStep = with(LocalDensity.current) { ROW_STEP.toPx() }
    val currentPosition = rememberUpdatedState(position)
    val currentAction = rememberUpdatedState(onAction)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            // A long press picks the page up; dragging it past a row's height moves it one place, as the move buttons do.
            .pointerInput(page.sourceIndex, count) {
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
                                if (target in 0 until count) {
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
    }
}

/** Undo, Discard and Save, in the order a person reads them: step back, drop everything, or keep it. */
@Composable
private fun ActionBar(
    dirty: Boolean,
    undoSteps: Int,
    saving: Boolean,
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
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OsSecondaryButton(
                text = stringResource(R.string.os_feature_pagetools_impl_organize_undo),
                onClick = { onAction(PageOrganizeAction.Undo) },
                enabled = undoSteps > 0 && !saving,
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_pagetools_impl_organize_discard),
                onClick = { onAction(PageOrganizeAction.Discard) },
                enabled = dirty && !saving,
            )
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_pagetools_impl_organize_save),
                onClick = { onAction(PageOrganizeAction.Save) },
                enabled = dirty && !saving,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
