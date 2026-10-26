// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsFailure
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSkeletonPageStack
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.pdf.OutputPage
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.WorkbenchJob
import app.openscanner.core.ui.osAssistedViewModel

/**
 * The page organizer (FR-PDF-001, R.14a): the page on the desk, the pages in order in a strip under it, and the move, turn and remove
 * controls for the page in front. Nothing is written until Save; Undo takes back the last change, and Discard drops them all (after a
 * confirm, and only while there are changes). Duplicate, insert and extract sit under Advanced.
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
    OrganizeContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}

@Composable
private fun OrganizeContent(
    state: PageOrganizeUiState,
    onAction: (PageOrganizeAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    // The page in front, by position; it follows the page when the page moves.
    var focus by rememberSaveable { mutableIntStateOf(0) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    val count = state.pages.size
    val at = focus.coerceIn(0, (count - 1).coerceAtLeast(0))
    val page = state.pages.getOrNull(at)
    val ready = state.status == OrganizeStatus.READY
    val working = workingJobOrNull(
        title = stringResource(R.string.os_feature_pagetools_impl_organize_working),
        busy = state.status == OrganizeStatus.SAVING,
        done = state.progressDone,
        total = state.progressTotal,
    )
    val keepEditing = stringResource(R.string.os_feature_pagetools_impl_organize_keep_editing)
    val job: WorkbenchJob = when {
        state.failedSave -> WorkbenchJob.Failed(
            reason = stringResource(errorTextRes(state.errorKey.orEmpty())),
            onTryAgain = { onAction(PageOrganizeAction.Save) },
        )

        working != null -> working
        state.extractedDocumentId != null -> WorkbenchJob.Done(
            title = stringResource(R.string.os_feature_pagetools_impl_organize_extracted_title),
            whereItWent = stringResource(R.string.os_feature_pagetools_impl_organize_extracted),
            nextStep = keepEditing,
            onNextStep = { onAction(PageOrganizeAction.DismissMessage) },
        )

        state.justSaved -> WorkbenchJob.Done(
            title = stringResource(R.string.os_feature_pagetools_impl_organize_saved_title),
            whereItWent = stringResource(R.string.os_feature_pagetools_impl_organize_saved),
            nextStep = keepEditing,
            onNextStep = { onAction(PageOrganizeAction.DismissMessage) },
        )

        else -> WorkbenchJob.Ready
    }

    // Leaving with unsaved changes asks first, as Discard does: the changes are only in this screen, so leaving drops them.
    val leave: () -> Unit = {
        if (state.dirty) {
            confirmLeave = true
        } else {
            onBack()
        }
    }
    BackHandler(enabled = state.dirty) { confirmLeave = true }

    OsWorkbench(
        title = stringResource(R.string.os_feature_pagetools_impl_organize_title),
        onBack = leave,
        primaryLabel = stringResource(R.string.os_feature_pagetools_impl_organize_save),
        onPrimary = { onAction(PageOrganizeAction.Save) },
        primaryEnabled = ready && state.dirty,
        page = { OrganizeDesk(state = state, page = page, at = at, count = count, onBack = onBack) },
        options = {
            OrganizeOptions(
                state = state,
                at = at,
                onAction = onAction,
                onMove = { delta ->
                    onAction(PageOrganizeAction.Move(at, delta))
                    focus = (at + delta).coerceIn(0, (count - 1).coerceAtLeast(0))
                },
                onRemove = {
                    onAction(PageOrganizeAction.Remove(at))
                    focus = at.coerceAtMost((count - 2).coerceAtLeast(0))
                },
                onDiscardAsk = { confirmDiscard = true },
            )
        },
        modifier = modifier,
        meta = state.title.ifEmpty { null },
        job = job,
        belowPage = if (ready && count > 0) {
            ({
                OrganizeStrip(
                    state = state,
                    at = at,
                    onFocus = { focus = it },
                    onPickUp = {
                        onAction(PageOrganizeAction.PickUp(it))
                        focus = it
                    },
                    onDropAt = {
                        onAction(PageOrganizeAction.DropAt(it))
                        focus = it
                    },
                )
            })
        } else {
            null
        },
        advancedInside = if (ready) listOf(stringResource(R.string.os_feature_pagetools_impl_organize_advanced_names)) else emptyList(),
        advanced = if (ready && page != null) ({ OrganizeAdvanced(state = state, at = at, onAction = onAction) }) else null,
    )

    if (confirmDiscard) {
        ConfirmSheet(
            title = stringResource(R.string.os_feature_pagetools_impl_organize_discard_title),
            consequence = stringResource(R.string.os_feature_pagetools_impl_organize_discard_body),
            confirmLabel = stringResource(R.string.os_feature_pagetools_impl_organize_discard),
            keepLabel = keepEditing,
            onConfirm = {
                confirmDiscard = false
                onAction(PageOrganizeAction.Discard)
            },
            onDismiss = { confirmDiscard = false },
        )
    }
    if (confirmLeave) {
        ConfirmSheet(
            title = stringResource(R.string.os_feature_pagetools_impl_organize_discard_title),
            consequence = stringResource(R.string.os_feature_pagetools_impl_organize_discard_body),
            confirmLabel = stringResource(R.string.os_feature_pagetools_impl_organize_discard),
            keepLabel = keepEditing,
            onConfirm = {
                confirmLeave = false
                onBack()
            },
            onDismiss = { confirmLeave = false },
        )
    }
    state.pickerAfter?.let {
        InsertPicker(
            documents = state.library,
            errorKey = state.errorKey,
            onPick = { onAction(PageOrganizeAction.InsertFrom(it)) },
            onClose = { onAction(PageOrganizeAction.ClosePicker) },
        )
    }
}

/**
 * The desk: the page in front. Its cover shows when it is the document's first page; any other page is paper with its place and its
 * source written on it. A document that will not open says so, and one still opening is a skeleton.
 */
@Composable
private fun OrganizeDesk(state: PageOrganizeUiState, page: OutputPage?, at: Int, count: Int, onBack: () -> Unit) {
    when (state.status) {
        OrganizeStatus.FAILED -> OsFailure(
            title = stringResource(R.string.os_feature_pagetools_impl_compress_open_failed),
            reason = stringResource(errorTextRes(state.errorKey.orEmpty())),
            fixLabel = stringResource(R.string.os_feature_pagetools_impl_back),
            onFix = onBack,
            modifier = Modifier.fillMaxSize(),
        )

        OrganizeStatus.LOADING, OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> OsSkeletonPageStack(
            modifier = Modifier.fillMaxSize(),
        )

        OrganizeStatus.READY, OrganizeStatus.SAVING -> {
            val source = page?.sourceIndex ?: -1
            CoverDesk(
                // The cover is this document's own first page; a page inserted from another file is that file's, not this one's.
                thumbPath = if (page?.isOwn == true && source == 0) state.thumbPath else null,
                description = if (page == null) null else {
                    if (page.isBlank) {
                        stringResource(R.string.os_feature_pagetools_impl_organize_blank)
                    } else {
                        stringResource(R.string.os_feature_pagetools_impl_organize_from, source + 1, page.rotation)
                    }
                },
                modifier = Modifier.fillMaxSize(),
                badge = if (page == null) null else {
                    stringResource(R.string.os_feature_pagetools_impl_organize_desk_page, at + 1, count)
                },
            )
        }
    }
}

/**
 * The options sheet for the page in front: its place and source, the move, turn and remove controls, Undo, and Discard changes while
 * there are changes.
 */
@Composable
private fun ColumnScope.OrganizeOptions(
    state: PageOrganizeUiState,
    at: Int,
    onAction: (PageOrganizeAction) -> Unit,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
    onDiscardAsk: () -> Unit,
) {
    if (state.status != OrganizeStatus.READY) {
        when (state.status) {
            OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> PasswordGate(
                status = state.status,
                onOpen = { onAction(PageOrganizeAction.Unlock(it)) },
            )

            else -> Unit
        }
        return
    }
    val count = state.pages.size
    val page = state.pages.getOrNull(at) ?: return
    Text(
        text = stringResource(R.string.os_feature_pagetools_impl_organize_page, at + 1),
        style = MaterialTheme.typography.titleSmall,
        color = OsTheme.colors.ink,
    )
    Text(
        text = if (page.isBlank) {
            stringResource(R.string.os_feature_pagetools_impl_organize_blank)
        } else {
            stringResource(R.string.os_feature_pagetools_impl_organize_from, page.sourceIndex + 1, page.rotation)
        },
        style = MaterialTheme.typography.bodySmall,
        color = OsTheme.colors.inkMuted,
    )
    if (state.picked != null) {
        PdfIntro(stringResource(R.string.os_feature_pagetools_impl_organize_drop_here))
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_cancel_move),
            onClick = { onAction(PageOrganizeAction.CancelPick) },
        )
    } else {
        PdfIntro(stringResource(R.string.os_feature_pagetools_impl_organize_pick_hint))
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_earlier),
            onClick = { onMove(-1) },
            enabled = at > 0,
        )
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_later),
            onClick = { onMove(1) },
            enabled = at < count - 1,
        )
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_rotate),
            onClick = { onAction(PageOrganizeAction.Rotate(at, 1)) },
        )
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_remove_page),
            onClick = onRemove,
            enabled = count > 1,
        )
    }
    Text(
        text = stringResource(
            if (state.dirty) R.string.os_feature_pagetools_impl_organize_unsaved else R.string.os_feature_pagetools_impl_organize_no_changes,
        ),
        style = MaterialTheme.typography.bodySmall,
        color = OsTheme.colors.inkMuted,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_organize_undo),
            onClick = { onAction(PageOrganizeAction.Undo) },
            enabled = state.undoSteps > 0,
        )
        // Only while there are changes, and it asks first: they cannot come back (D5).
        OsTextButton(
            text = stringResource(R.string.os_feature_pagetools_impl_organize_discard),
            onClick = onDiscardAsk,
            enabled = state.dirty,
        )
    }
    if (!state.failedSave) state.errorKey?.let { PdfErrorLine(it) }
}

/**
 * The pages in order, one tile each, under the desk: the page in front is shaded, and a tap puts another page in front. A long press
 * picks a page up, and the next tile tapped is where it goes (as the workbench's Pick and Drop does); tapping the picked tile again
 * puts it back. Each tile has a key of its own, so a move reuses the tiles it did not touch.
 */
@Composable
private fun OrganizeStrip(
    state: PageOrganizeUiState,
    at: Int,
    onFocus: (Int) -> Unit,
    onPickUp: (Int) -> Unit,
    onDropAt: (Int) -> Unit,
) {
    val keys = remember(state.pages) { tileKeysOf(state.pages) }
    LazyRow(
        Modifier.fillMaxWidth().height(STRIP_HEIGHT),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        itemsIndexed(state.pages, key = { index, _ -> keys[index] }) { position, _ ->
            val chosen = position == at
            val picked = position == state.picked
            val description = if (picked) {
                stringResource(R.string.os_feature_pagetools_impl_organize_picked, position + 1)
            } else {
                stringResource(R.string.os_feature_pagetools_impl_organize_page, position + 1)
            }
            Box(
                Modifier
                    .size(width = TILE_WIDTH, height = TILE_HEIGHT)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (chosen) OsTheme.colors.accentSoft else OsTheme.colors.field)
                    .then(if (picked) Modifier.border(2.dp, OsTheme.colors.accent, RoundedCornerShape(10.dp)) else Modifier)
                    .combinedClickable(
                        onClick = { if (state.picked != null) onDropAt(position) else onFocus(position) },
                        onLongClick = { onPickUp(position) },
                    )
                    .semantics { contentDescription = description },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "${position + 1}",
                    style = MaterialTheme.typography.labelMedium,
                    color = OsTheme.colors.ink,
                )
            }
        }
    }
}

/** Advanced: the less common page actions for the page in front, and extraction of the selected pages. */
@Composable
private fun ColumnScope.OrganizeAdvanced(state: PageOrganizeUiState, at: Int, onAction: (PageOrganizeAction) -> Unit) {
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_pagetools_impl_menu_duplicate),
        onClick = { onAction(PageOrganizeAction.Duplicate(at)) },
    )
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_pagetools_impl_menu_insert_blank),
        onClick = { onAction(PageOrganizeAction.InsertBlank(at)) },
    )
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_pagetools_impl_menu_insert_document),
        onClick = { onAction(PageOrganizeAction.OpenPicker(at)) },
    )
    OsSecondaryButton(
        text = stringResource(
            if (at in state.selected) R.string.os_feature_pagetools_impl_menu_deselect else R.string.os_feature_pagetools_impl_menu_select,
        ),
        onClick = { onAction(PageOrganizeAction.ToggleSelect(at)) },
    )
    if (state.selected.isNotEmpty()) {
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_organize_extract, state.selected.size),
            onClick = { onAction(PageOrganizeAction.ExtractSelected) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    // The Advanced sheet hides the options' error line, so an extraction or insertion that fails says so here too.
    if (!state.failedSave) state.errorKey?.let { PdfErrorLine(it) }
}

/** The library's PDF documents, one tap each, to insert every page of one after the page the picker was opened on. */
@Composable
private fun InsertPicker(
    documents: List<Document>,
    errorKey: String?,
    onPick: (DocumentId) -> Unit,
    onClose: () -> Unit,
) {
    OsBottomSheet(
        onDismiss = onClose,
        title = stringResource(R.string.os_feature_pagetools_impl_insert_pick),
    ) {
        if (documents.isEmpty()) {
            PdfIntro(stringResource(R.string.os_feature_pagetools_impl_merge_none_available))
        }
        // A document that cannot be inserted says why here, where the person is choosing; the picker stays open for another.
        errorKey?.let { PdfErrorLine(it) }
        documents.forEach { document ->
            OsListRow(title = document.title, onClick = { onPick(document.id) })
        }
        OsTextButton(
            text = stringResource(R.string.os_feature_pagetools_impl_insert_cancel),
            onClick = onClose,
        )
    }
}

private val STRIP_HEIGHT = 64.dp
private val TILE_WIDTH = 56.dp
private val TILE_HEIGHT = 48.dp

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
