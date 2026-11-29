// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.sign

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
        extras = rememberToolExtras(documentId),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    OrganizeContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
        pictureOf = viewModel::pagePicture,
        turns = viewModel::quarterTurnsShown,
    )
}

@Composable
private fun OrganizeContent(
    state: PageOrganizeUiState,
    onAction: (PageOrganizeAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier,
    pictureOf: suspend (OutputPage, Int) -> String?,
    turns: (OutputPage) -> Int,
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
    // An extraction that is writing counts its pages and can be stopped (A6b-031); it is not drawn until it has counted them.
    val extractWorking = workingJobOrNull(
        title = stringResource(R.string.os_feature_pagetools_impl_organize_extracting),
        busy = state.extracting,
        done = state.extractDone,
        total = state.extractTotal,
        onStop = { onAction(PageOrganizeAction.StopExtract) },
    )
    val keepEditing = stringResource(R.string.os_feature_pagetools_impl_organize_keep_editing)
    val job: WorkbenchJob = when {
        state.failedSave -> WorkbenchJob.Failed(
            reason = stringResource(errorTextRes(state.errorKey.orEmpty())),
            onTryAgain = { onAction(PageOrganizeAction.Save) },
        )

        working != null -> working

        extractWorking != null -> extractWorking

        state.extractedDocumentId != null -> WorkbenchJob.Done(
            title = stringResource(R.string.os_feature_pagetools_impl_organize_extracted_title),
            whereItWent = stringResource(R.string.os_feature_pagetools_impl_organize_extracted),
            nextStep = keepEditing,
            onNextStep = { onAction(PageOrganizeAction.DismissMessage) },
        )

        state.justSaved -> WorkbenchJob.Done(
            title = stringResource(R.string.os_feature_pagetools_impl_organize_saved_title),
            whereItWent = if (state.placementsTaken > 0) {
                pluralStringResource(
                    R.plurals.os_feature_pagetools_impl_organize_saved_signatures_taken,
                    state.placementsTaken,
                    state.placementsTaken,
                )
            } else {
                stringResource(R.string.os_feature_pagetools_impl_organize_saved)
            },
            nextStep = keepEditing,
            onNextStep = { onAction(PageOrganizeAction.DismissMessage) },
        )

        else -> WorkbenchJob.Ready
    }

    // A save or an extraction that is writing is not left: leaving would cancel it part way (Stop ends an extraction).
    val writing = state.status == OrganizeStatus.SAVING || state.extracting
    // Leaving with unsaved changes asks first, as Discard does: the changes are only in this screen, so leaving drops them.
    val leave: () -> Unit = {
        when {
            writing -> Unit
            state.dirty -> confirmLeave = true
            else -> onBack()
        }
    }
    BackHandler(enabled = state.dirty || writing) { leave() }

    OsWorkbench(
        title = stringResource(R.string.os_feature_pagetools_impl_organize_title),
        onBack = leave,
        primaryLabel = stringResource(R.string.os_feature_pagetools_impl_organize_save),
        onPrimary = { onAction(PageOrganizeAction.Save) },
        primaryEnabled = ready && state.dirty,
        page = {
            OrganizeDesk(
                state = state,
                page = page,
                at = at,
                count = count,
                onBack = onBack,
                pictureOf = pictureOf,
                turns = turns,
            )
        },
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
            (
                {
                    OrganizeStrip(
                        state = state,
                        at = at,
                        pictureOf = pictureOf,
                        turns = turns,
                        onFocus = { focus = it },
                        onPickUp = {
                            onAction(PageOrganizeAction.PickUp(it))
                            focus = it
                        },
                        onDropAt = {
                            onAction(PageOrganizeAction.DropAt(it))
                            focus = it
                        },
                        onDragMove = { from, delta ->
                            onAction(PageOrganizeAction.Move(from, delta))
                            // The page moved is the one in front, so the desk follows it.
                            focus = (from + delta).coerceIn(0, (count - 1).coerceAtLeast(0))
                        },
                        onDragStart = { onAction(PageOrganizeAction.BeginDrag) },
                        onDragEnd = { position ->
                            onAction(PageOrganizeAction.EndDrag)
                            // A long press that moved no page leaves that page picked up; dropping it where it is puts it back.
                            onAction(PageOrganizeAction.DropAt(position))
                        },
                    )
                }
            )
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
 * The desk: the page in front, drawn as its file shows it and turned as the person has turned it, with its place in the document in a
 * corner. A blank page, or one whose file cannot be drawn, is paper with its place and its source written on it. A document that will
 * not open says so, and one still opening is a skeleton.
 */
@Composable
private fun OrganizeDesk(
    state: PageOrganizeUiState,
    page: OutputPage?,
    at: Int,
    count: Int,
    onBack: () -> Unit,
    pictureOf: suspend (OutputPage, Int) -> String?,
    turns: (OutputPage) -> Int,
) {
    when (state.status) {
        OrganizeStatus.FAILED -> {
            OsFailure(
                title = stringResource(R.string.os_feature_pagetools_impl_compress_open_failed),
                reason = stringResource(errorTextRes(state.errorKey.orEmpty())),
                fixLabel = stringResource(R.string.os_feature_pagetools_impl_back),
                onFix = onBack,
                modifier = Modifier.fillMaxSize(),
            )
        }

        OrganizeStatus.LOADING, OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> {
            OsSkeletonPageStack(
                modifier = Modifier.fillMaxSize(),
            )
        }

        OrganizeStatus.READY, OrganizeStatus.SAVING -> {
            val source = page?.sourceIndex ?: -1
            val description = if (page == null) {
                null
            } else {
                if (page.isBlank) {
                    stringResource(R.string.os_feature_pagetools_impl_organize_blank)
                } else {
                    stringResource(R.string.os_feature_pagetools_impl_organize_from, source + 1, page.rotation)
                }
            }
            val picture by produceState<String?>(null, state.revision, page) {
                value = page?.let { pictureOf(it, DESK_PICTURE_PX) }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .semantics { description?.let { contentDescription = it } },
            ) {
                TurnedPageThumbnail(
                    path = picture,
                    quarterTurns = if (page == null) 0 else turns(page),
                    description = null,
                    modifier = Modifier.fillMaxSize(),
                )
                if (page != null) {
                    DeskBadge(
                        text = stringResource(R.string.os_feature_pagetools_impl_organize_desk_page, at + 1, count),
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                    )
                }
            }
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
            if (state.dirty) {
                R.string.os_feature_pagetools_impl_organize_unsaved
            } else {
                R.string.os_feature_pagetools_impl_organize_no_changes
            },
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
 * The pages in order, one tile each, under the desk: each tile shows its page's picture, the page in front is shaded, and a tap puts
 * another page in front. A long press picks a page up, and the next tile tapped is where it goes (as the workbench's Pick and Drop
 * does); tapping the picked tile again puts it back. A long press that moves drags the page along the strip: each row the drag crosses
 * moves it one place (A6-011). TalkBack picks a page up from the tile's custom action. Each tile has a key of its own, so a move reuses
 * the tiles it did not touch.
 */
@Composable
private fun OrganizeStrip(
    state: PageOrganizeUiState,
    at: Int,
    pictureOf: suspend (OutputPage, Int) -> String?,
    turns: (OutputPage) -> Int,
    onFocus: (Int) -> Unit,
    onPickUp: (Int) -> Unit,
    onDropAt: (Int) -> Unit,
    onDragMove: (Int, Int) -> Unit,
    onDragStart: () -> Unit,
    onDragEnd: (Int) -> Unit,
) {
    val keys = remember(state.pages) { tileKeysOf(state.pages) }
    // One tile and its gap: the distance a drag must cross for the page to move one place.
    val step = with(LocalDensity.current) { (TILE_WIDTH + STRIP_GAP).toPx() }
    val pickLabel = stringResource(R.string.os_feature_pagetools_impl_organize_pick_up)
    // The strip scrolls while a dragged page is held within one tile of either end, so a long drag reaches the pages off screen (R10b-010).
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LazyRow(
        Modifier.fillMaxWidth().height(STRIP_HEIGHT),
        state = listState,
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(STRIP_GAP),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        itemsIndexed(state.pages, key = { index, _ -> keys[index] }) { position, page ->
            val chosen = position == at
            val picked = position == state.picked
            // A page chosen for extraction shows a dot, so the person can see which pages the Extract action will take.
            val selected = position in state.selected
            val description = if (picked) {
                stringResource(R.string.os_feature_pagetools_impl_organize_picked, position + 1)
            } else {
                stringResource(R.string.os_feature_pagetools_impl_organize_page, position + 1)
            }
            val selectedWord = stringResource(R.string.os_feature_pagetools_impl_organize_selected)
            // The picture is drawn off the main thread the first time the tile is shown, and again when the file is read again.
            val picture by produceState<String?>(null, state.revision, page) {
                value = pictureOf(page, STRIP_PICTURE_PX)
            }
            // The gesture outlives a move (the tile keeps its key), so it reads the tile's place and callbacks as they are now.
            val latestPosition by rememberUpdatedState(position)
            val latestPick by rememberUpdatedState(onPickUp)
            val latestMove by rememberUpdatedState(onDragMove)
            val latestBegin by rememberUpdatedState(onDragStart)
            val latestEnd by rememberUpdatedState(onDragEnd)
            PageTile(
                picture = picture,
                quarterTurns = turns(page),
                number = "${position + 1}",
                chosen = chosen,
                marked = selected,
                modifier = Modifier
                    .size(width = TILE_WIDTH, height = TILE_HEIGHT)
                    .then(if (picked) Modifier.border(2.dp, OsTheme.colors.accent, RoundedCornerShape(10.dp)) else Modifier)
                    .pointerInput(Unit) {
                        var carried = 0f
                        // The finger's x in the strip's viewport, kept by each drag event. The strip scrolls while it is at an edge.
                        var fingerX = 0f
                        var autoScroll: Job? = null
                        detectDragGesturesAfterLongPress(
                            onDragStart = { offset ->
                                carried = 0f
                                latestBegin()
                                latestPick(latestPosition)
                                viewportXOf(listState, latestPosition, offset.x)?.let { fingerX = it }
                                autoScroll?.cancel()
                                autoScroll = scope.launch {
                                    while (true) {
                                        delay(AUTO_SCROLL_FRAME_MS)
                                        autoScrollAtEdge(listState, fingerX, step)
                                    }
                                }
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                viewportXOf(listState, latestPosition, change.position.x)?.let { fingerX = it }
                                carried += amount.x
                                val rows = DragReorder.steps(carried, step)
                                // One place per event: the page's new place is read back before the next move is made.
                                if (rows != 0) {
                                    val direction = rows.sign
                                    latestMove(latestPosition, direction)
                                    carried = DragReorder.remainder(carried, step, direction)
                                }
                            },
                            onDragEnd = {
                                carried = 0f
                                autoScroll?.cancel()
                                latestEnd(latestPosition)
                            },
                            onDragCancel = {
                                carried = 0f
                                autoScroll?.cancel()
                                latestEnd(latestPosition)
                            },
                        )
                    }
                    .clickable { if (state.picked != null) onDropAt(position) else onFocus(position) }
                    .semantics {
                        contentDescription = description
                        if (selected) stateDescription = selectedWord
                        customActions = listOf(
                            CustomAccessibilityAction(pickLabel) {
                                latestPick(latestPosition)
                                true
                            },
                        )
                    },
            )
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
            text = pluralStringResource(R.plurals.os_feature_pagetools_impl_organize_extract, state.selected.size, state.selected.size),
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

private val STRIP_HEIGHT = 72.dp
private val TILE_WIDTH = 48.dp
private val TILE_HEIGHT = 60.dp
private val STRIP_GAP = 8.dp

/** The x of a point on the tile at [position], in the strip's viewport; null while that tile is not on screen. */
private fun viewportXOf(listState: LazyListState, position: Int, pointerX: Float): Float? {
    val tile = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == position } ?: return null
    return tile.offset + pointerX
}

/** Scrolls the strip one step toward the end the finger is held within [edge] px of; does nothing elsewhere. */
private suspend fun autoScrollAtEdge(listState: LazyListState, fingerX: Float, edge: Float) {
    val layout = listState.layoutInfo
    when {
        fingerX < layout.viewportStartOffset + edge -> listState.scrollBy(-AUTO_SCROLL_PX)
        fingerX > layout.viewportEndOffset - edge -> listState.scrollBy(AUTO_SCROLL_PX)
    }
}

private const val AUTO_SCROLL_PX = 16f
private const val AUTO_SCROLL_FRAME_MS = 16L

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
