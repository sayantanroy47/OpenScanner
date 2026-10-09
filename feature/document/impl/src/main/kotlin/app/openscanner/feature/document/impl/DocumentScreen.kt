// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import android.content.ActivityNotFoundException
import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.designsystem.component.BadgeTone
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.StatusBadge
import app.openscanner.core.designsystem.component.UndoHost
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.extract.DocumentFields
import app.openscanner.core.domain.stack.SeparatorReader
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.processingStateLabel
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.time.toJavaInstant

/**
 * The document screen (FR-EDT-008, FR-LIB-005).
 *
 * A page grid, multi-select page operations with one undo, rotate and reset per page, rename, a
 * details sheet and delete-with-undo. The renderer arrives in Phase 5; until then a page shows its
 * recipe state, which is what makes "re-crop without loss" verifiable later.
 *
 * ## `DocumentSession` is gone (1.1-19 step 5)
 *
 * This screen used to take a `DocumentSession` — an app-scoped holder whose only job was to carry the
 * route's `documentId` to a ViewModel constructor, because Navigation 3 gives each entry a
 * `ViewModelStore` but does not pass route arguments to a constructor. **Assisted injection replaces it
 * exactly:** the id now travels in `CreationExtras` under [DocumentViewModel.DOCUMENT_ID], and a
 * `CreationExtras` value is per-creation by construction. The holder existed to work around a gap that
 * `assistedMetroViewModel` does not have, so keeping it would have been a second way to do one thing.
 *
 * The screen also no longer receives a repository or an actions object; the ViewModel is injected.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onShare: () -> Unit = {},
    /**
     * Opens the editor on a page (M1 task 1.2-07).
     *
     * **It carries the page id, because `EditorRoute` requires one** — the editor opens on a specific page, and
     * this screen is the only thing that knows which page the user is looking at. The entry could not supply it
     * and would have had to pass `""`, which compiles and is wrong.
     *
     * A callback rather than a route, for the same reason [onShare] is: this screen says *that* the user asked to
     * edit, and the entry that installed it owns where that goes.
     */
    onEdit: (pageId: String) -> Unit = {},
    /** Opens the page viewer on a page, where its text can be selected and corrected (M1 1.8-09). */
    onReadText: (pageId: String) -> Unit = {},
    /** Brings pictures or files in as more pages of this document (M1 1.12-01, FR-EDT-008). */
    onInsertFile: () -> Unit = {},
    /** Opens the passport and ID photo maker on a page (M1 1.20-02, FR-EDT-020). */
    onMakeIdPhoto: (pageId: String) -> Unit = {},
    /** Opens the table of a page as cells to read and correct (M1 1.22-02). */
    onOpenTable: (pageId: String) -> Unit = {},
    /** Opens the check of an evidence document's record (M1 1.23-04). */
    onVerify: () -> Unit = {},
    undoHost: UndoHost? = null,
) {
    val viewModel = osAssistedViewModel<DocumentViewModel>(
        key = "document-${documentId.value}",
        extras = documentId.asCreationExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()

    // The plural for a deleted-page count is resolved from these resources rather than from a
    // composable call, because the count is known only when the selection bar reports it. It is
    // `LocalResources` and not `LocalContext.current.resources` so that a configuration change
    // invalidates the reader and the quantity string cannot go stale (LocalContextResourcesRead).
    val resources = LocalResources.current
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val noTextMessage = stringResource(R.string.os_feature_document_impl_copy_no_text)
    val copiedMessage = stringResource(R.string.os_feature_document_impl_copy_done)
    val noContactsMessage = stringResource(R.string.os_feature_document_impl_contact_no_app)
    var pendingUndo by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pendingUndo) {
        val message = pendingUndo ?: return@LaunchedEffect
        undoHost?.showUndo(message, undoLabel) { viewModel.onAction(DocumentAction.UndoDelete) }
        pendingUndo = null
    }

    OsScreen(
        title = state.document?.title ?: stringResource(R.string.os_feature_document_impl_title),
        // The board's metadata line: pages, size, paper size and when it was saved. It replaces a bare
        // "Page 1 of 6", which told the user where they were in the *grid* but nothing about the document —
        // and the page position is still shown, at the end, because it is the one part that changes as they
        // scroll.
        subtitle = state.document?.let { document ->
            documentMetadataLine(document, state.currentPageIndex, state.pages.size)
        },
        modifier = modifier,
        trailing = {
            OsIconButton(
                icon = Icons.Filled.Share,
                contentDescription = stringResource(
                    app.openscanner.core.ui.R.string.os_core_ui_action_share,
                ),
                onClick = onShare,
            )
            OsIconButton(
                icon = Icons.Filled.Info,
                contentDescription = stringResource(R.string.os_feature_document_impl_cd_details),
                onClick = { viewModel.onAction(DocumentAction.ToggleDetails) },
            )
        },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            if (state.document?.docType == DocumentType.EVIDENCE && !state.selectionMode) {
                EvidenceBar(onVerify = onVerify)
            }
            if (state.document?.docType == DocumentType.TABLE && !state.selectionMode && state.pages.isNotEmpty()) {
                val current = state.pages.getOrElse(state.currentPageIndex) { state.pages.first() }
                TableBar(onOpen = { onOpenTable(current.id.value) })
            }
            SelectionBar(
                state = state,
                onAction = viewModel::onAction,
                onMakeIdPhoto = onMakeIdPhoto,
            ) { count ->
                pendingUndo = resources.getQuantityString(
                    R.plurals.os_feature_document_impl_pages_deleted,
                    count,
                    count,
                )
            }

            if (state.pages.isEmpty() && !state.loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_document_impl_empty_title),
                        message = stringResource(R.string.os_feature_document_impl_empty_message),
                    )
                }
            } else {
                // `weight(1f)` rather than `fillMaxSize`, so the action bar below keeps its height. The grid
                // used to take the whole column, which is the other half of why this bar could not simply be
                // appended: with `fillMaxSize` it would have been pushed off the bottom of the screen.
                PageGrid(
                    pages = state.pages,
                    selected = state.selected,
                    selectionMode = state.selectionMode,
                    onOpen = { onEdit(it.value) },
                    onVisiblePage = { viewModel.onAction(DocumentAction.GoToPage(it)) },
                    onToggle = { viewModel.onAction(DocumentAction.ToggleSelection(it)) },
                    onMove = { pageId, delta ->
                        viewModel.onAction(DocumentAction.MovePage(pageId, delta))
                    },
                    onRotate = { pageId -> viewModel.onAction(DocumentAction.RotatePage(pageId, 90)) },
                    onReset = { pageId -> viewModel.onAction(DocumentAction.ResetPage(pageId)) },
                    modifier = Modifier.weight(1f),
                )
            }

            // The board's action bar, below the body and above the dock. Hidden while pages are selected,
            // because `SelectionBar` is then the bar for what the user is doing — two bars at once would make
            // "Delete" ambiguous about *what* it deletes.
            if (!state.selectionMode && state.pages.isNotEmpty()) {
                DocumentActionBar(
                    onShare = onShare,
                    // The page the user is on. `currentPageIndex` is what the metadata line and the grid share,
                    // so "the page you are looking at" means one thing on this screen rather than two.
                    onEdit = {
                        state.pages.getOrNull(state.currentPageIndex)?.let { onEdit(it.id.value) }
                    },
                    onReadText = {
                        state.pages.getOrNull(state.currentPageIndex)?.let { onReadText(it.id.value) }
                    },
                    // The current page's recognised text (M1 1.8-10); a page with none says so instead of copying
                    // an empty string, which would look like it worked.
                    onCopyText = {
                        scope.launch {
                            val text = viewModel.currentPageText()
                            if (text.isBlank()) {
                                undoHost?.show(noTextMessage)
                            } else {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("OpenScanner", text)))
                                undoHost?.show(copiedMessage)
                            }
                        }
                    },
                    copyTextEnabled = true,
                    onInsertFile = onInsertFile,
                    onDelete = { viewModel.onAction(DocumentAction.TrashDocument) },
                )
            }
        }
    }

    if (state.detailsVisible) {
        state.document?.let { document ->
            DetailsSheet(
                document = document,
                onRename = { viewModel.onAction(DocumentAction.ShowRename) },
                onFields = { viewModel.onAction(DocumentAction.ShowFields) },
                onMerge = { viewModel.onAction(DocumentAction.ShowMove(merge = true)) },
                onDelete = {
                    viewModel.onAction(DocumentAction.TrashDocument)
                    viewModel.onAction(DocumentAction.DismissDetails)
                    onBack()
                },
                onDismiss = { viewModel.onAction(DocumentAction.DismissDetails) },
            )
        }
    }

    val notice = state.notice
    LaunchedEffect(notice) {
        if (notice == null) return@LaunchedEffect
        val message = moveNoticeText(resources, notice)
        if (notice.undo != null) {
            undoHost?.showUndo(message, undoLabel) { notice.undo.invoke() }
        } else {
            undoHost?.show(message)
        }
        viewModel.onAction(DocumentAction.NoticeShown)
    }

    state.moveSheet?.let { sheet ->
        MoveSheetContent(
            merge = sheet == MoveSheet.MERGE,
            targets = state.moveTargets,
            onPick = { target ->
                viewModel.onAction(
                    if (sheet ==
                        MoveSheet.MERGE
                    )
                        DocumentAction.MergeInto(target!!)
                    else
                        DocumentAction.MoveSelected(target),
                )
            },
            onDismiss = { viewModel.onAction(DocumentAction.DismissMove) },
        )
    }

    if (state.fieldsVisible) {
        FieldsSheets(
            docType = state.document?.docType,
            fields = state.fields,
            reading = state.fieldsReading,
            onReadAgain = { viewModel.onAction(DocumentAction.ReadFields) },
            onDismiss = { viewModel.onAction(DocumentAction.DismissFields) },
            onNoContactsApp = { undoHost?.show(noContactsMessage) },
        )
    }

    if (state.renameVisible) {
        state.document?.let { document ->
            RenameSheet(
                initial = document.title,
                onConfirm = { viewModel.onAction(DocumentAction.Rename(it)) },
                onDismiss = { viewModel.onAction(DocumentAction.DismissRename) },
            )
        }
    }
}

/**
 * The board's metadata line: `3 pages · 1.9 MB · A4 · saved 09:14`.
 *
 * Composed of the parts that exist, in the board's order, and **each part is omitted rather than faked when
 * its value is unknown** — a paper size the document does not carry is left out instead of shown as "A4",
 * because a wrong metadata line is read as fact.
 *
 * The page position moves to the end here rather than replacing the line, which is what the app used to show:
 * "Page 1 of 6" alone told the user where they were in the grid and nothing about the document.
 */
@Composable
private fun documentMetadataLine(document: Document, currentPageIndex: Int, pageCount: Int): String {
    val parts = buildList {
        if (pageCount > 0) {
            add(
                pluralStringResource(
                    R.plurals.os_feature_document_impl_meta_pages,
                    pageCount,
                    pageCount,
                ),
            )
        }
        document.sizeBytes.takeIf { it > 0 }?.let { add(formatBytes(it)) }
        // `updatedAt` is the board's "saved 09:14". **A paper size is not drawn**, because `Document` does not
        // carry one — the board's `A4` comes from the export preset's page geometry, which is applied at export
        // rather than stored on the document. Showing "A4" here would be a guess about paper the app has not
        // been told, and a wrong metadata line is read as fact.
        add(
            stringResource(
                R.string.os_feature_document_impl_meta_saved,
                formatClock(document.updatedAt),
            ),
        )
        if (pageCount > 0) {
            add(
                stringResource(
                    R.string.os_feature_document_impl_page_of,
                    currentPageIndex + 1,
                    pageCount,
                ),
            )
        }
    }
    return parts.joinToString(" · ")
}

/**
 * `09:14` in the device's own locale and time zone.
 *
 * `DateTimeFormatter.ofLocalizedTime(SHORT)` rather than a pattern: the board's `09:14` is a 24-hour clock,
 * which is right for the board's locale and wrong for a user whose phone shows 9:14 AM. The metadata line is
 * read at a glance, so it follows the phone.
 *
 * `kotlin.time.Instant` has its own formatting but no *localised* formatting, and this line is the one place
 * the app shows a clock — so the conversion to `java.time` at the boundary is worth the import.
 */
private fun formatClock(instant: kotlin.time.Instant): String = DateTimeFormatter
    .ofLocalizedTime(FormatStyle.SHORT)
    .withZone(ZoneId.systemDefault())
    .format(instant.toJavaInstant())

/** `1.9 MB`, in the board's own units: one decimal above a megabyte, whole kilobytes below. */
private fun formatBytes(bytes: Long): String {
    val kb = bytes / 1024.0
    return if (kb < 1024) {
        "%.0f KB".format(kb)
    } else {
        "%.1f MB".format(kb / 1024.0)
    }
}

/**
 * The board's bottom actions: `Share · Edit · Copy text · Delete`.
 *
 * ## Two rows, because one does not fit and the first two attempts both failed visibly
 *
 * The board draws all four in one row at 430 dp. At the app's 320 dp baseline that does not fit, and the two
 * obvious fixes are both wrong:
 *
 * 1. **Natural widths** pushed `Delete` off the right edge — a destructive action the user cannot reach. The
 *    baseline showed it immediately.
 * 2. **Equal weights** squeezed the labels instead, so `Edit` wrapped to `Edi/t` and `Delete` to `De/let/e`.
 *    Readable in the sense that the letters were all present, and useless as a control.
 *
 * So the primary gets its own full-width row and the three quiet actions share the row above it. That is
 * **the board's own reading order with the line break moved** — the accent stays the last thing before the dock,
 * which is where a thumb is, and no label is truncated at any width.
 *
 * ## Why the primary is the accent on this screen
 *
 * `Share` is the one action a document screen is for, so it spends the Saffron — which is exactly why the
 * `OsChip` filter row on Search must not.
 *
 * ## `Copy text` is drawn and disabled, not hidden
 *
 * It copies the current page's recognised text, which does not exist until Phase 1.8. Drawing it disabled is
 * honest — the control is visibly present, visibly unavailable, and a TalkBack user is told so rather than
 * finding nothing. A hidden action would leave a gap in the layout for the next phase to rediscover.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun DocumentActionBar(
    onShare: () -> Unit,
    onEdit: () -> Unit,
    onReadText: () -> Unit,
    onCopyText: () -> Unit,
    onInsertFile: () -> Unit,
    onDelete: () -> Unit,
    copyTextEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        // A flow, not a row: four text actions do not fit side by side on a narrow phone, and a row squeezes the last
        // one into a column of single letters. The flow wraps whole buttons onto a second line instead.
        FlowRow(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.Center,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OsTextButton(
                text = stringResource(R.string.os_feature_document_impl_action_edit),
                onClick = onEdit,
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_document_impl_action_read_text),
                onClick = onReadText,
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_document_impl_action_copy_text),
                onClick = onCopyText,
                enabled = copyTextEnabled,
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_document_impl_action_insert_file),
                onClick = onInsertFile,
            )
            OsTextButton(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_delete),
                onClick = onDelete,
                color = OsTheme.colors.error,
            )
        }
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_document_impl_action_share),
            onClick = onShare,
            icon = Icons.Filled.Share,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
        )
    }
}

/** An evidence document's way into the check of its record (M1 1.23-04). */
@Composable
private fun EvidenceBar(onVerify: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        OsChip(
            text = stringResource(R.string.os_feature_document_impl_verify_open),
            selected = true,
            onClick = onVerify,
        )
    }
}

/** A table document's way into its cells (M1 1.22-02). */
@Composable
private fun TableBar(onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        OsChip(text = stringResource(R.string.os_feature_document_impl_table_open), selected = true, onClick = onOpen)
    }
}

/** The bar that replaces the header while pages are selected. */
@Composable
private fun SelectionBar(
    state: DocumentUiState,
    onAction: (DocumentAction) -> Unit,
    onMakeIdPhoto: (String) -> Unit,
    onDeleted: (Int) -> Unit,
) {
    if (!state.selectionMode) return
    val selectedIds = state.selected.toList()
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = selectedIds.size.toString(),
            color = OsTheme.colors.accent,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        OsChip(
            text = stringResource(R.string.os_feature_document_impl_duplicate_pages),
            onClick = { onAction(DocumentAction.DuplicateSelected(selectedIds)) },
        )
        Spacer(Modifier.width(8.dp))
        OsChip(
            text = stringResource(R.string.os_feature_document_impl_move_pages),
            onClick = { onAction(DocumentAction.ShowMove()) },
        )
        if (selectedIds.size >= 2) {
            Spacer(Modifier.width(8.dp))
            OsChip(
                text = stringResource(
                    if (state.stitching) {
                        R.string.os_feature_document_impl_stitching
                    } else {
                        R.string.os_feature_document_impl_stitch_pages
                    },
                ),
                onClick = { onAction(DocumentAction.StitchSelected) },
                enabled = !state.stitching,
            )
        }
        if (selectedIds.size == 1) {
            Spacer(Modifier.width(8.dp))
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_id_photo),
                onClick = { onMakeIdPhoto(selectedIds.single().value) },
            )
        }
        if (selectedIds.size in GLARE_SHOTS) {
            Spacer(Modifier.width(8.dp))
            OsChip(
                text = stringResource(
                    if (state.fusing) {
                        R.string.os_feature_document_impl_removing_glare
                    } else {
                        R.string.os_feature_document_impl_remove_glare
                    },
                ),
                onClick = { onAction(DocumentAction.RemoveGlareSelected) },
                enabled = !state.fusing,
            )
        }
        Spacer(Modifier.width(8.dp))
        OsIconButton(
            icon = Icons.Filled.Delete,
            contentDescription = stringResource(
                app.openscanner.core.ui.R.string.os_core_ui_action_delete,
            ),
            onClick = {
                onDeleted(selectedIds.size)
                onAction(DocumentAction.DeleteSelected)
            },
        )
        OsIconButton(
            icon = Icons.Filled.Close,
            contentDescription = stringResource(
                app.openscanner.core.ui.R.string.os_core_ui_action_clear_selection,
            ),
            onClick = { onAction(DocumentAction.ClearSelection) },
        )
    }
}

/**
 * The page grid (FR-EDT-008, M1 1.5-13).
 *
 * A tap opens the page in the review screen, a long press **and drag** moves it, and a long press that does not move
 * selects it (and once anything is selected, a tap toggles). The move and rotate buttons stay on every cell for the
 * people who cannot drag: nothing here needs a gesture that has no button.
 *
 * With more than a screenful of pages a scrubber appears under the grid, because scrolling a 300-page scan with a
 * thumb is the part nobody enjoys.
 *
 * [modifier] is passed in rather than fixed, because the screen gives it `weight(1f)` so the action bar below keeps
 * its height. A `fillMaxSize` here would have pushed that bar off the bottom of the screen.
 */
@Composable
private fun PageGrid(
    pages: List<Page>,
    selected: Set<PageId>,
    selectionMode: Boolean,
    onOpen: (PageId) -> Unit,
    onToggle: (PageId) -> Unit,
    onMove: (PageId, Int) -> Unit,
    onRotate: (PageId) -> Unit,
    onReset: (PageId) -> Unit,
    onVisiblePage: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val gridState = rememberLazyGridState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var dragging by remember { mutableStateOf<PageId?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }

    // Read through a flow, not in composition: the first visible index changes on every scroll frame, and reading it
    // while composing would recompose the whole grid for it.
    var visiblePage by remember { mutableIntStateOf(0) }
    LaunchedEffect(gridState) {
        androidx.compose.runtime.snapshotFlow { gridState.firstVisibleItemIndex }.collect {
            visiblePage = it
            onVisiblePage(it)
        }
    }

    Column(modifier.padding(horizontal = 16.dp)) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(minSize = 150.dp),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 148.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(
                items = pages,
                key = { _, page -> page.id.value },
                contentType = { _, _ -> "page" },
            ) { index, page ->
                val isDragged = dragging == page.id
                PageCell(
                    page = page,
                    position = index,
                    total = pages.size,
                    isSelected = page.id in selected,
                    isDragged = isDragged,
                    dragOffset = if (isDragged) dragOffset else Offset.Zero,
                    selectionMode = selectionMode,
                    onOpen = { onOpen(page.id) },
                    onToggle = { onToggle(page.id) },
                    onDragStart = {
                        dragging = page.id
                        dragOffset = Offset.Zero
                    },
                    onDrag = { delta -> dragOffset += delta },
                    onDragEnd = { cancelled ->
                        val from = index
                        val info = gridState.layoutInfo.visibleItemsInfo
                        val self = info.firstOrNull { it.index == from }
                        if (self != null && !PageReorder.isTap(dragOffset.x, dragOffset.y, TAP_SLOP_PX)) {
                            val cells = info.map {
                                PageReorder.Cell(
                                    it.index,
                                    it.offset.x.toFloat(),
                                    it.offset.y.toFloat(),
                                    (it.offset.x + it.size.width).toFloat(),
                                    (it.offset.y + it.size.height).toFloat(),
                                )
                            }
                            val centre = Offset(
                                self.offset.x + self.size.width / 2f + dragOffset.x,
                                self.offset.y + self.size.height / 2f + dragOffset.y,
                            )
                            val to = PageReorder.target(cells, centre.x, centre.y, from)
                            if (to != from) onMove(page.id, to - from)
                        } else if (!cancelled) {
                            onToggle(page.id)
                        }
                        dragging = null
                        dragOffset = Offset.Zero
                    },
                    onMove = { delta -> onMove(page.id, delta) },
                    onRotate = { onRotate(page.id) },
                    onReset = { onReset(page.id) },
                )
            }
        }
        if (pages.size > SCRUBBER_FROM) {
            PageScrubber(
                pageCount = pages.size,
                current = visiblePage,
                onScrub = { index -> scope.launch { gridState.scrollToItem(index) } },
            )
        }
    }
}

/** A slider over the page numbers: "go to page N" on a long document (M1 1.5-13). */
@Composable
private fun PageScrubber(pageCount: Int, current: Int, onScrub: (Int) -> Unit) {
    val label = stringResource(R.string.os_feature_document_impl_cd_scrubber)
    Row(
        Modifier.fillMaxWidth().padding(bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Slider(
            value = current.toFloat(),
            onValueChange = { onScrub(it.toInt().coerceIn(0, pageCount - 1)) },
            valueRange = 0f..(pageCount - 1).toFloat(),
            modifier = Modifier.weight(1f).semantics { contentDescription = label },
        )
        Text(
            text = stringResource(R.string.os_feature_document_impl_scrubber_position, current + 1, pageCount),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun PageCell(
    page: Page,
    position: Int,
    total: Int,
    isSelected: Boolean,
    isDragged: Boolean,
    dragOffset: Offset,
    selectionMode: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: (cancelled: Boolean) -> Unit,
    onMove: (Int) -> Unit,
    onRotate: () -> Unit,
    onReset: () -> Unit,
) {
    val pageDescription = stringResource(R.string.os_feature_document_impl_cd_page, position + 1)
    Column(
        Modifier.graphicsLayer {
            translationX = dragOffset.x
            translationY = dragOffset.y
            alpha = if (isDragged) DRAG_ALPHA else 1f
        },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .clip(RoundedCornerShape(OsTheme.shape.thumbnail))
                .background(if (isSelected) OsTheme.colors.accentSoft else OsTheme.colors.paper)
                .pointerInput(page.id, selectionMode) {
                    detectTapGestures(onTap = { if (selectionMode) onToggle() else onOpen() })
                }
                .pointerInput(page.id) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { onDragStart() },
                        onDrag = { change, delta ->
                            change.consume()
                            onDrag(delta)
                        },
                        onDragEnd = { onDragEnd(false) },
                        onDragCancel = { onDragEnd(true) },
                    )
                }
                .semantics {
                    contentDescription = pageDescription
                    selected = isSelected
                    role = Role.Button
                },
            contentAlignment = Alignment.Center,
        ) {
            PageThumbnail(
                path = page.thumbPath,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
            )
            Text(
                text = (position + 1).toString(),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(OsTheme.colors.paper)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
            if (!page.recipe.isPristine) {
                StatusBadge(
                    text = stringResource(R.string.os_feature_document_impl_edited),
                    tone = BadgeTone.ACTIVE,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp),
                )
            }
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OsIconButton(
                icon = Icons.Filled.Edit,
                contentDescription = stringResource(R.string.os_feature_document_impl_cd_rotate),
                onClick = onRotate,
                size = 40.dp,
            )
            OsIconButton(
                icon = Icons.Filled.Close,
                contentDescription = stringResource(R.string.os_feature_document_impl_cd_reset),
                onClick = onReset,
                size = 40.dp,
            )
            Spacer(Modifier.weight(1f))
            OsIconButton(
                icon = Icons.Filled.KeyboardArrowUp,
                contentDescription = stringResource(R.string.os_feature_document_impl_move_left),
                onClick = { onMove(-1) },
                enabled = position > 0,
                size = 40.dp,
            )
            OsIconButton(
                icon = Icons.Filled.KeyboardArrowDown,
                contentDescription = stringResource(R.string.os_feature_document_impl_move_right),
                onClick = { onMove(1) },
                enabled = position < total - 1,
                size = 40.dp,
            )
        }
    }
}

private const val SCRUBBER_FROM = 12
private const val TAP_SLOP_PX = 16f
private const val DRAG_ALPHA = 0.85f

/** The details sheet (FR-LIB-005). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailsSheet(
    document: Document,
    onRename: () -> Unit,
    onFields: () -> Unit,
    onMerge: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsTheme.colors.surfaceRaised,
        contentColor = OsTheme.colors.ink,
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.os_feature_document_impl_details_title),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                OsIconButton(
                    icon = Icons.Filled.Edit,
                    contentDescription = stringResource(
                        R.string.os_feature_document_impl_cd_rename,
                    ),
                    onClick = onRename,
                )
            }
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_pages),
                value = document.pageCount.toString(),
            )
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_size),
                value = android.text.format.Formatter.formatShortFileSize(context, document.sizeBytes),
            )
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_source),
                value = document.sourceMode.id.replace('_', ' '),
            )
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_type),
                value = document.docType.id.replace('_', ' '),
            )
            // The number off the paper's ASN label and the code read from it (M1 1.16-03), when there are any.
            document.asn?.let { asn ->
                DetailRow(
                    label = stringResource(R.string.os_feature_document_impl_details_asn),
                    value = SeparatorReader.asnLabel(asn),
                )
            }
            document.barcode?.let { code ->
                DetailRow(
                    label = stringResource(R.string.os_feature_document_impl_details_barcode),
                    value = code,
                )
            }
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_status),
                value = document.processingState.processingStateLabel(),
            )
            // A card and a passport are read into fields (M1 1.14); the row opens what was read.
            val fieldsLabel = when (document.docType) {
                DocumentType.BUSINESS_CARD -> R.string.os_feature_document_impl_contact_details
                DocumentType.PASSPORT -> R.string.os_feature_document_impl_passport_details
                else -> null
            }
            if (fieldsLabel != null) {
                OsTextButton(
                    text = stringResource(fieldsLabel),
                    onClick = onFields,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
            if (document.pageCount > 0) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_document_impl_merge_into),
                    onClick = onMerge,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
            OsTextButton(
                text = stringResource(R.string.os_feature_document_impl_delete_document),
                onClick = onDelete,
                color = OsTheme.colors.error,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }
}

/** Where to put the pages (or this document's pages): a new document, or one of the others (M1 1.18-03). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoveSheetContent(
    merge: Boolean,
    targets: List<Document>,
    onPick: (DocumentId?) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsTheme.colors.surfaceRaised,
        contentColor = OsTheme.colors.ink,
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text(
                text = stringResource(
                    if (merge) {
                        R.string.os_feature_document_impl_merge_title
                    } else {
                        R.string.os_feature_document_impl_move_title
                    },
                ),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            if (!merge) {
                OsListRow(
                    title = stringResource(R.string.os_feature_document_impl_move_new_document),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onPick(null) },
                )
            }
            if (targets.isEmpty() && merge) {
                Text(
                    text = stringResource(R.string.os_feature_document_impl_move_no_other),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
            targets.forEach { target ->
                OsListRow(
                    title = target.title,
                    subtitle = pluralStringResource(
                        R.plurals.os_feature_document_impl_meta_pages,
                        target.pageCount,
                        target.pageCount,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onPick(target.id) },
                )
            }
        }
    }
}

private fun plural(resources: android.content.res.Resources, id: Int, count: Int): String =
    resources.getQuantityString(id, count, count)

/** What a move, merge or stitch did, in words (M1 1.18-03). */
private fun moveNoticeText(resources: android.content.res.Resources, notice: MoveNotice): String = when (notice.kind) {
    MoveNotice.Kind.MOVED -> {
        plural(resources, R.plurals.os_feature_document_impl_notice_moved, notice.pages)
    }

    MoveNotice.Kind.SPLIT -> {
        plural(resources, R.plurals.os_feature_document_impl_notice_split, notice.pages)
    }

    MoveNotice.Kind.MERGED -> {
        plural(resources, R.plurals.os_feature_document_impl_notice_merged, notice.pages)
    }

    MoveNotice.Kind.STITCHED -> {
        resources.getString(R.string.os_feature_document_impl_notice_stitched_one)
    }

    MoveNotice.Kind.STITCH_NO_OVERLAP -> {
        resources.getString(R.string.os_feature_document_impl_stitch_no_overlap)
    }

    MoveNotice.Kind.STITCH_AMBIGUOUS -> {
        resources.getString(R.string.os_feature_document_impl_stitch_ambiguous)
    }

    MoveNotice.Kind.STITCH_FAILED -> {
        resources.getString(R.string.os_feature_document_impl_stitch_failed)
    }

    MoveNotice.Kind.GLARE_FUSED -> {
        resources.getString(R.string.os_feature_document_impl_notice_glare_fused, notice.pages)
    }

    MoveNotice.Kind.GLARE_NO_MATCH -> {
        resources.getString(R.string.os_feature_document_impl_glare_no_match)
    }

    MoveNotice.Kind.GLARE_FAILED -> {
        resources.getString(R.string.os_feature_document_impl_glare_failed)
    }
}

/** How many shots of one print can be combined: two to four (M1 1.20-01). */
private val GLARE_SHOTS = 2..4

/** The sheet for what was read off a card or a passport, and the hand-off to the Contacts app (M1 1.14). */
@Composable
private fun FieldsSheets(
    docType: DocumentType?,
    fields: DocumentFields?,
    reading: Boolean,
    onReadAgain: () -> Unit,
    onDismiss: () -> Unit,
    onNoContactsApp: () -> Unit,
) {
    val context = LocalContext.current
    when (docType) {
        DocumentType.BUSINESS_CARD -> ContactSheet(
            draft = (fields as? DocumentFields.Contact)?.draft,
            reading = reading,
            onAdd = { draft ->
                try {
                    context.startActivity(ContactIntent.insert(draft))
                    onDismiss()
                } catch (_: ActivityNotFoundException) {
                    onNoContactsApp()
                }
            },
            onReadAgain = onReadAgain,
            onDismiss = onDismiss,
        )

        DocumentType.PASSPORT -> PassportSheet(
            mrz = (fields as? DocumentFields.Passport)?.mrz,
            reading = reading,
            onReadAgain = onReadAgain,
            onDismiss = onDismiss,
        )

        else -> Unit
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    OsListRow(
        title = label,
        modifier = Modifier.fillMaxWidth(),
        trailing = {
            Text(
                text = value,
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

/** Rename, as a sheet rather than a dialog: the field is the whole content (FR-LIB-005). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RenameSheet(
    initial: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember(initial) { mutableStateOf(initial) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsTheme.colors.surfaceRaised,
        contentColor = OsTheme.colors.ink,
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(
                text = stringResource(R.string.os_feature_document_impl_rename_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                label = { Text(stringResource(R.string.os_feature_document_impl_rename_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            OsPrimaryButton(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_done),
                onClick = { onConfirm(value) },
                enabled = value.isNotBlank(),
            )
        }
    }
}

/**
 * The route's document id, as the `CreationExtras` an assisted ViewModel reads.
 *
 * `MutableCreationExtras` directly rather than through a helper, because there is no helper:
 * `CreationExtras` is an interface with one implementation, and this is the whole of constructing one.
 * **Built per call rather than remembered**, so two documents cannot share an entry — which is the
 * property `DocumentSession` got wrong by being one app-scoped holder with one mutable field.
 */
private fun DocumentId.asCreationExtras(): CreationExtras =
    MutableCreationExtras().apply { set(DocumentViewModel.DOCUMENT_ID, this@asCreationExtras) }
