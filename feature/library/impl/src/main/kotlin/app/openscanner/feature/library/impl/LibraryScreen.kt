// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.ButtonTone
import app.openscanner.core.designsystem.component.EmptyScene
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperStack
import app.openscanner.core.designsystem.component.UndoHost
import app.openscanner.core.designsystem.component.osHoverTint
import app.openscanner.core.designsystem.component.osPointer
import app.openscanner.core.designsystem.component.stackTilt
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.layout.OsWindowClass
import app.openscanner.core.designsystem.layout.OsWindowLayout
import app.openscanner.core.designsystem.motion.SharedKeys
import app.openscanner.core.designsystem.motion.osSharedElement
import app.openscanner.core.designsystem.motion.pressScale
import app.openscanner.core.designsystem.motion.riseIn
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExternalPdf
import app.openscanner.core.model.KitId
import app.openscanner.core.model.LibraryFilter
import app.openscanner.core.model.LibrarySort
import app.openscanner.core.model.PersonId
import app.openscanner.core.model.ProcessingState
import app.openscanner.core.model.SortKey
import app.openscanner.core.ui.OsCollapsedTitleBar
import app.openscanner.core.ui.OsContextItem
import app.openscanner.core.ui.OsContextMenu
import app.openscanner.core.ui.OsGroupHeading
import app.openscanner.core.ui.OsLargeTitle
import app.openscanner.core.ui.DRAG_OUT_DOCUMENT_MIME
import app.openscanner.core.ui.LibraryCardRoute
import app.openscanner.core.ui.LocalDragOutSource
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.followPress
import app.openscanner.core.ui.routeLibraryCard
import app.openscanner.core.ui.startDragOut
import app.openscanner.core.ui.keyboard.OnShortcut
import app.openscanner.core.ui.keyboard.OsShortcut
import app.openscanner.core.ui.onSecondaryClick
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.statusLabelRes
import app.openscanner.core.ui.titleCollapse
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.text.DateFormat
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/**
 * The library screen (FR-LIB-001, FR-LIB-005, FR-LIB-006).
 *
 * A search field at the top, the recent documents as page stacks, the draft-recovery banner and the
 * empty state that teaches the first scan. Documents come from Room, so anything the pipeline or the
 * camera writes shows up here without an event bus (ARD 9).
 *
 * **The screen no longer receives a repository or an actions object (1.1-19 step 5).** It used to take
 * both and hand them to `LibraryViewModel`; now the ViewModel carries `@Inject`/`@ViewModelKey` and the
 * graph supplies them, so `osViewModel<LibraryViewModel>()` needs no lambda. That is the migration's
 * whole point â€” a screen's signature shrinks to the callbacks that are genuinely the screen's, which is
 * also what a screenshot test has to construct.
 */
@Composable
fun LibraryScreen(
    onOpenDocument: (DocumentId) -> Unit,
    onOpenTrash: () -> Unit,
    onScan: () -> Unit,
    onResumeDraft: (DocumentId) -> Unit,
    onSearch: () -> Unit,
    onOpenOutside: (String) -> Unit,
    /** Runs a recipe on the selected documents (FR-WFL-003). Null leaves the action out of the selection menu. */
    onRunRecipe: ((List<DocumentId>) -> Unit)? = null,
    modifier: Modifier = Modifier,
    undoHost: UndoHost? = null,
    onImport: () -> Unit = {},
    /** Opens the IDs and cards shelf from its Home tile (M2 6.6, FR-UX-013). */
    onOpenShelf: () -> Unit = {},
    /** Opens an application kit from its Home tile (M2 6.6, FR-UX-013). */
    onOpenKit: (KitId) -> Unit = {},
    /** Opens a person, pet, vehicle or home from its Home tile (M2 6.6, FR-UX-013). */
    onOpenPerson: (PersonId) -> Unit = {},
    /** Opens a smart folder from its Home tile, with its search run (M6 6.4, FR-UX-013). */
    onOpenSmartFolder: (String) -> Unit = {},
    /** Opens the Tools hub, one tap from Home (FR-LIB-009). */
    onTools: () -> Unit = {},
) {
    val viewModel = osViewModel<LibraryViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val recentOutside by viewModel.recentOutside.collectAsStateWithLifecycle()
    val shareStarter = rememberShareStarter()

    // The undo snackbar is the app's answer to a destructive action (FR-UX-005).
    val trashedMessage = stringResource(R.string.os_feature_library_impl_trashed_message)
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    val trashedSeveral = pluralStringResource(
        R.plurals.os_feature_library_impl_trashed_several,
        state.lastTrashedCount,
        state.lastTrashedCount,
    )
    LaunchedEffect(state.lastTrashed) {
        if (state.lastTrashed == null) return@LaunchedEffect
        val message = if (state.lastTrashedCount > 1) trashedSeveral else trashedMessage
        val ids = state.lastTrashedIds
        undoHost?.showUndo(message, undoLabel) { viewModel.onAction(LibraryAction.UndoTrash(ids)) }
        viewModel.onAction(LibraryAction.DismissUndo)
    }
    val mergedMessage = state.justMerged?.let { pluralStringResource(R.plurals.os_feature_library_impl_merged, it, it) }
    LaunchedEffect(state.justMerged) {
        if (mergedMessage == null) return@LaunchedEffect
        undoHost?.showUndo(mergedMessage, undoLabel) { viewModel.onAction(LibraryAction.UndoMerge) }
        viewModel.onAction(LibraryAction.DismissMerge)
    }
    // Every bulk action (FR-LIB-004) reports what it did with one Undo, shown by the same snackbar.
    val notice = state.notice
    val noticeText = notice?.let { noticeMessage(it) }
    LaunchedEffect(notice) {
        if (notice == null || noticeText == null) return@LaunchedEffect
        if (notice.undoable) {
            undoHost?.showUndo(noticeText, undoLabel) { viewModel.onAction(LibraryAction.UndoNotice(notice.token)) }
        } else {
            undoHost?.show(noticeText)
        }
        viewModel.onAction(LibraryAction.DismissNotice)
    }
    // A share starts the system sheet with the files the export made, once, then the request is cleared.
    LaunchedEffect(state.shareRequest) {
        val files = state.shareRequest ?: return@LaunchedEffect
        shareStarter(files)
        viewModel.onAction(LibraryAction.ShareConsumed)
    }
    // Back leaves the selection first, then the folder it is in; only then does it leave the screen.
    BackHandler(enabled = state.selecting) { viewModel.onAction(LibraryAction.ClearSelection) }
    val parentFolder = state.breadcrumb.dropLast(1).lastOrNull()?.id
    BackHandler(enabled = !state.selecting && state.folder != null) {
        viewModel.onAction(LibraryAction.OpenFolder(parentFolder))
    }
    // Delete on a hardware keyboard trashes the selection, as the selection bar's Trash does, with the same undo
    // (FR-UX-008).
    OnShortcut(OsShortcut.DELETE) {
        if (state.selecting) {
            viewModel.onAction(LibraryAction.TrashSelected)
            true
        } else {
            false
        }
    }

    val context = LocalContext.current
    val librarySize = remember(state.libraryBytes, context) {
        android.text.format.Formatter.formatShortFileSize(context, state.libraryBytes)
    }
    val title = stringResource(R.string.os_feature_library_impl_library_title)
    // "214 documents · 1.2 GB on this phone", the board's line under the title. At the top level both numbers are the whole
    // library's, documents in folders included; inside a folder or under a filter the count is what is listed there.
    val shownCount = if (state.folder == null && !state.filtering) state.libraryCount else state.total + state.pinned.size
    val countLine = if (state.loading || shownCount == 0) {
        null
    } else {
        pluralStringResource(R.plurals.os_feature_library_impl_count_line, shownCount, shownCount, librarySize)
    }
    // The newest scan of the day leads the library as the Continue card (idea board 13), and leaves the grid below. It is the
    // library's card, so it shows at the top level only, and never while a filter narrows the list or a selection is made.
    val latest = remember(state.documents, state.selecting, state.filtering, state.folder) {
        if (state.selecting || state.filtering || state.folder != null) {
            null
        } else {
            state.documents.maxByOrNull { it.updatedAt }?.takeIf { it.isToday() }
        }
    }
    val groups = rememberGroups(state.documents.filter { it.id != latest?.id }, state.sort)
    val listLayout = state.layout == LibraryLayout.LIST
    val glass = rememberGlassState()
    val gridState = rememberLazyGridState()
    val collapse by gridState.titleCollapse()
    // The grid asks for its next window when the person nears the end of the one it has (FR-LIB-003).
    val nearEnd by remember {
        derivedStateOf {
            val info = gridState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= info.totalItemsCount - LOAD_AHEAD
        }
    }
    LaunchedEffect(nearEnd, state.hasMore, state.documents.size) {
        if (nearEnd && state.hasMore) viewModel.onAction(LibraryAction.LoadMore)
    }
    val dismissSheet = { viewModel.onAction(LibraryAction.DismissSheet) }
    val selectedDocuments = (state.documents + state.pinned).filter { it.id in state.selected }
    // The columns follow the width of this pane, not of the window: a list pane beside a document has fewer
    // (FR-UX-008).
    BoxWithConstraints(modifier.fillMaxSize()) {
        val columns = OsWindowLayout.libraryColumns(OsWindowClass.forWidth(maxWidth.value))
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            modifier = Modifier.fillMaxSize().glassSource(glass),
            // Leave room for the floating dock.
            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 0.dp, bottom = 148.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // The big wide title scrolls away with the list and collapses into the glass bar (idea board 15).
            item(key = "title", span = { GridItemSpan(maxLineSpan) }) {
                OsLargeTitle(
                    title = title,
                    subtitle = countLine,
                    trailing = { LibraryActions(state.trashCount, onOpenTrash, onImport, onTools) },
                )
            }
            item(key = "search", span = { GridItemSpan(maxLineSpan) }) {
                SearchField(onClick = onSearch, modifier = Modifier.riseIn(index = 0))
            }
            // Home's pinned tiles (M2 6.6, FR-UX-013): shelves, kits, folders and people, one tap each.
            item(key = "home", span = { GridItemSpan(maxLineSpan) }) {
                HomeTilesRow(
                    currentFolder = state.folder,
                    onOpenShelf = onOpenShelf,
                    onOpenFolder = { viewModel.onAction(LibraryAction.OpenFolder(it)) },
                    onOpenKit = onOpenKit,
                    onOpenPerson = onOpenPerson,
                    onOpenSmartFolder = onOpenSmartFolder,
                )
            }
            if (state.breadcrumb.isNotEmpty()) {
                item(key = "crumbs", span = { GridItemSpan(maxLineSpan) }) {
                    Breadcrumb(crumbs = state.breadcrumb, onOpen = { viewModel.onAction(LibraryAction.OpenFolder(it)) })
                }
            }
            item(key = "toolbar", span = { GridItemSpan(maxLineSpan) }) {
                ToolbarRow(
                    sort = state.sort,
                    filterCount = state.filter.activeCount(),
                    grid = !listLayout,
                    onSortAndFilter = { viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.Filter)) },
                    onLayout = { viewModel.onAction(LibraryAction.ChangeLayout(it)) },
                    onNewFolder = { viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.NewFolder)) },
                )
            }
            state.recoverableDraft?.let { draft ->
                item(key = "resume", span = { GridItemSpan(maxLineSpan) }) {
                    ResumeCard(
                        draft = draft,
                        onResume = { onResumeDraft(draft.id) },
                        onDiscard = { viewModel.onAction(LibraryAction.DiscardDraft(draft.id)) },
                        modifier = Modifier.riseIn(index = 1),
                    )
                }
            }
            latest?.let { document ->
                item(key = "continue-${document.id.value}", span = { GridItemSpan(maxLineSpan) }) {
                    ContinueCard(
                        document = document,
                        onContinue = { onOpenDocument(document.id) },
                        onAddPages = { onResumeDraft(document.id) },
                        modifier = Modifier.riseIn(index = 1),
                    )
                }
            }
            // Files opened from other apps belong to no folder, so they are listed at the top level only.
            if (!state.filtering && state.folder == null && recentOutside.isNotEmpty()) {
                item(key = "outside-recent", span = { GridItemSpan(maxLineSpan) }) {
                    OutsideRecentSection(
                        recent = recentOutside,
                        onOpen = onOpenOutside,
                        onForget = { viewModel.forgetOutside(it) },
                    )
                }
            }
            if (!state.filtering) {
                state.subfolders.forEach { folder ->
                    item(key = "folder-${folder.id.value}", span = { GridItemSpan(maxLineSpan) }) {
                        FolderTile(
                            folder = folder,
                            onOpen = { viewModel.onAction(LibraryAction.OpenFolder(folder.id)) },
                            onRename = { viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.RenameFolder(folder))) },
                            onDelete = { viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.DeleteFolder(folder))) },
                        )
                    }
                }
            }
            if (state.pinned.isNotEmpty()) {
                item(key = "pinned", span = { GridItemSpan(maxLineSpan) }) {
                    PinnedRow(
                        pinned = state.pinned,
                        selected = state.selected,
                        selecting = state.selecting,
                        onOpen = onOpenDocument,
                        onSelect = { viewModel.onAction(LibraryAction.ToggleSelected(it)) },
                    )
                }
            }
            if (state.isEmpty) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_library_impl_empty_title),
                        scene = EmptyScene.LIBRARY,
                        message = stringResource(R.string.os_feature_library_impl_empty_message),
                        modifier = Modifier.padding(top = 40.dp),
                        action = {
                            OsPrimaryButton(
                                text = stringResource(R.string.os_feature_library_impl_scan_action),
                                onClick = onScan,
                                // Ink: the orb docked below is this screen's one Saffron thing (1.2-06).
                                tone = ButtonTone.INK,
                            )
                        },
                    )
                }
            } else if (!state.loading && state.documents.isEmpty() && state.pinned.isEmpty() && state.subfolders.isEmpty()) {
                item(key = "nomatch", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = stringResource(R.string.os_feature_library_impl_nothing_matches),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 24.dp),
                    )
                }
            }
            var position = 2
            groups.forEach { group ->
                if (group.headed) {
                    item(key = "header-${group.key}", span = { GridItemSpan(maxLineSpan) }) {
                        OsGroupHeading(text = group.label(), count = group.documents.size)
                    }
                }
                group.documents.forEach { document ->
                    val index = position++
                    val toggle = { viewModel.onAction(LibraryAction.ToggleSelected(document.id)) }
                    // While choosing, a tap chooses; otherwise it opens. A long press always chooses.
                    val open = if (state.selecting) toggle else ({ onOpenDocument(document.id) })
                    if (listLayout) {
                        item(key = "row-${document.id.value}", span = { GridItemSpan(maxLineSpan) }, contentType = "row") {
                            DocumentListRow(
                                document = document,
                                line = document.cardLine(group.kind),
                                selected = document.id in state.selected,
                                onClick = open,
                                onLongClick = toggle,
                                modifier = Modifier.riseIn(index = index),
                                selection = { state.selected.toList() },
                            )
                        }
                    } else {
                        item(key = document.id.value, contentType = "document") {
                            DocumentCard(
                                document = document,
                                group = group.kind,
                                selected = document.id in state.selected,
                                onClick = open,
                                onSelect = toggle,
                                onTrash = { viewModel.onAction(LibraryAction.TrashDocument(document.id)) },
                                onRetry = { viewModel.onAction(LibraryAction.Retry(document.id)) },
                                modifier = Modifier.riseIn(index = index),
                                selection = { state.selected.toList() },
                            )
                        }
                    }
                }
            }
        }
        if (collapse > 0f) {
            OsCollapsedTitleBar(
                title = title,
                collapse = { collapse },
                glassState = glass,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
        if (state.selecting) {
            SelectionBar(
                glass = glass,
                count = state.selected.size,
                pinnedAll = selectedDocuments.isNotEmpty() && selectedDocuments.all { it.pinned },
                canMerge = state.selected.size > 1,
                onClear = { viewModel.onAction(LibraryAction.ClearSelection) },
                onMove = { viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.MoveSelection)) },
                onTag = { viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.Tags)) },
                onShare = { viewModel.onAction(LibraryAction.ShareSelection) },
                onPin = { viewModel.onAction(LibraryAction.PinSelection(pinned = !selectedDocuments.all { it.pinned })) },
                onColor = { viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.Colour)) },
                onMerge = { viewModel.onAction(LibraryAction.MergeSelected) },
                onRecipe = onRunRecipe?.let { run -> { run(state.selected) } },
                onTrash = { viewModel.onAction(LibraryAction.TrashSelected) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 16.dp, end = 16.dp, bottom = 118.dp),
            )
        }
    }

    when (val sheet = state.sheet) {
        LibrarySheet.Filter -> FilterSheet(
            filter = state.filter,
            sort = state.sort,
            tags = state.tags,
            onFilter = { viewModel.onAction(LibraryAction.ChangeFilter(it)) },
            onSort = { viewModel.onAction(LibraryAction.ChangeSort(it)) },
            onDismiss = dismissSheet,
        )

        LibrarySheet.Tags -> TagSheet(
            tags = state.tags,
            selectedCounts = state.selectedTagCounts,
            selectionSize = state.selected.size,
            onApply = { add, remove -> viewModel.onAction(LibraryAction.TagSelection(add, remove)) },
            onCreate = { viewModel.onAction(LibraryAction.CreateTag(it)) },
            onDismiss = dismissSheet,
        )

        LibrarySheet.MoveSelection -> FolderPickerSheet(
            folders = state.folders,
            current = state.folder,
            exclude = null,
            onPick = { viewModel.onAction(LibraryAction.MoveSelection(it)) },
            onDismiss = dismissSheet,
        )

        LibrarySheet.NewFolder -> NameFolderSheet(
            title = R.string.os_feature_library_impl_new_folder_title,
            initial = "",
            onConfirm = { viewModel.onAction(LibraryAction.CreateFolder(it)) },
            onDismiss = dismissSheet,
        )

        is LibrarySheet.RenameFolder -> NameFolderSheet(
            title = R.string.os_feature_library_impl_rename_folder_title,
            initial = sheet.folder.name,
            onConfirm = { viewModel.onAction(LibraryAction.RenameFolder(sheet.folder.id, it)) },
            onDismiss = dismissSheet,
        )

        is LibrarySheet.DeleteFolder -> DeleteFolderSheet(
            folder = sheet.folder,
            onDelete = { viewModel.onAction(LibraryAction.DeleteFolder(sheet.folder.id, it)) },
            onDismiss = dismissSheet,
        )

        LibrarySheet.Colour -> ColorSheet(
            selectionSize = state.selected.size,
            onPick = { viewModel.onAction(LibraryAction.ColorSelection(it)) },
            onDismiss = dismissSheet,
        )

        null -> Unit
    }
}

/** How many documents the grid loads ahead of the end: the window grows when the person is this many rows from its last. */
private const val LOAD_AHEAD = 12

/** The number of narrowing choices in force: a tag, a colour, a type and a text state each count once. */
private fun LibraryFilter.activeCount(): Int = listOfNotNull(tag, color, type, ocr).size

/** The words a bulk action's notice says, in the form its count calls for. */
@Composable
private fun noticeMessage(notice: LibraryNotice): String {
    val count = notice.count
    return when (notice.kind) {
        NoticeKind.MOVED -> pluralStringResource(R.plurals.os_feature_library_impl_notice_moved, count, count)
        NoticeKind.TAGGED -> pluralStringResource(R.plurals.os_feature_library_impl_notice_tagged, count, count)
        NoticeKind.UNTAGGED -> pluralStringResource(R.plurals.os_feature_library_impl_notice_untagged, count, count)
        NoticeKind.PINNED -> pluralStringResource(R.plurals.os_feature_library_impl_notice_pinned, count, count)
        NoticeKind.UNPINNED -> pluralStringResource(R.plurals.os_feature_library_impl_notice_unpinned, count, count)
        NoticeKind.COLORED -> stringResource(R.string.os_feature_library_impl_notice_colored)
        NoticeKind.SHARED -> pluralStringResource(R.plurals.os_feature_library_impl_notice_shared, count, count)
        NoticeKind.FOLDER_DELETED -> stringResource(R.string.os_feature_library_impl_notice_folder_deleted)
        NoticeKind.FOLDER_CREATED -> stringResource(R.string.os_feature_library_impl_notice_folder_created)
        NoticeKind.TAG_DELETED -> stringResource(R.string.os_feature_library_impl_notice_tag_deleted)
        NoticeKind.FAILED -> stringResource(R.string.os_feature_library_impl_notice_failed)
    }
}

/**
 * Trash, Import and Tools beside the title. Bringing files in is the library's job (FR-LIB-001), so its door is here, and
 * the Tools hub (FR-LIB-009) is one tap from Home beside it.
 */
@Composable
private fun LibraryActions(trashCount: Int, onOpenTrash: () -> Unit, onImport: () -> Unit, onTools: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (trashCount > 0) {
            OsChip(
                text = stringResource(R.string.os_feature_library_impl_trash_action) + " " + trashCount,
                onClick = onOpenTrash,
            )
        }
        OsChip(text = stringResource(R.string.os_feature_library_impl_import_action), onClick = onImport)
        OsChip(text = stringResource(R.string.os_feature_library_impl_tools_action), onClick = onTools)
    }
}

/**
 * The newest scan of the day as a large tilted sheet with Continue and Add pages (idea board 13), so the step after a
 * scan is always one tap away. Continue opens the document; Add pages opens the camera on it.
 */
@Composable
private fun ContinueCard(
    document: Document,
    onContinue: () -> Unit,
    onAddPages: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val since = remember(document.updatedAt) {
        DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
            .format(Instant.ofEpochMilli(document.updatedAt.toEpochMilliseconds()).atZone(ZoneId.systemDefault()))
    }
    Row(
        modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PaperStack(
            pageCount = document.pageCount,
            interaction = interaction,
            tilt = -3.5f,
            coverModifier = Modifier.osSharedElement(SharedKeys.cover(document.id.value)),
            modifier = Modifier
                .padding(start = 6.dp, top = 12.dp, end = 12.dp, bottom = 6.dp)
                .size(width = 128.dp, height = 166.dp)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = onContinue,
                ),
        ) {
            PageThumbnail(
                path = document.coverThumbPath,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.os_feature_library_impl_continue_eyebrow),
                color = OsTheme.colors.accent,
                style = MaterialTheme.typography.labelSmall,
            )
            Text(
                text = document.title,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(
                    R.string.os_feature_library_impl_size_and_pages,
                    pluralStringResource(
                        R.plurals.os_feature_library_impl_pages,
                        document.pageCount,
                        document.pageCount,
                    ),
                    since,
                ),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall.tabular(),
            )
            Spacer(Modifier.height(6.dp))
            OsSecondaryButton(
                text = stringResource(R.string.os_feature_library_impl_continue_action),
                onClick = onContinue,
                modifier = Modifier.fillMaxWidth(),
            )
            OsSecondaryButton(
                text = stringResource(R.string.os_feature_library_impl_add_pages_action),
                icon = OsIcons.Add,
                onClick = onAddPages,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** True when this document changed today, in the phone's time zone. */
private fun Document.isToday(): Boolean {
    val zone = ZoneId.systemDefault()
    val day = Instant.ofEpochMilli(updatedAt.toEpochMilliseconds()).atZone(zone).toLocalDate()
    return day == LocalDate.now(zone)
}

/** How a document's day is written on its card: a time today, a weekday this week, a date before that. */
private enum class Group(@param:StringRes val label: Int) {
    TODAY(R.string.os_feature_library_impl_group_today),
    WEEK(R.string.os_feature_library_impl_group_week),
    EARLIER(R.string.os_feature_library_impl_group_earlier),
}

/**
 * One heading's documents. Today and This week are one group each; older documents fall into one group per month
 * ("September", or "September 2025" for another year), so a long library reads as a calendar (idea board 15).
 */
private data class DocumentGroup(
    val kind: Group,
    val month: YearMonth?,
    val documents: List<Document>,
    /** False when the order is not by a date: the list is then one run with no heading over it. */
    val headed: Boolean = true,
) {
    val key: String get() = month?.toString() ?: kind.name

    @Composable
    fun label(): String {
        if (month == null) return stringResource(kind.label)
        val pattern = if (month.year == LocalDate.now().year) "LLLL" else "LLLL yyyy"
        return remember(month, pattern) { DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(month) }
    }
}

/**
 * The documents in the order the library asked for, under date headings when that order is a date. The headings follow the
 * chosen date (created or changed) over runs of the list as it came; re-sorting by the change date here had thrown away a
 * sort by name, size or pages, and those orders now show as one list without headings.
 */
@Composable
private fun rememberGroups(documents: List<Document>, sort: LibrarySort): List<DocumentGroup> = remember(documents, sort) {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val dateOf: ((Document) -> kotlin.time.Instant)? = when (sort.key) {
        SortKey.MODIFIED -> { document -> document.updatedAt }
        SortKey.CREATED -> { document -> document.createdAt }
        else -> null
    }
    if (dateOf == null) return@remember if (documents.isEmpty()) emptyList() else listOf(
        DocumentGroup(Group.EARLIER, month = null, documents = documents, headed = false),
    )
    val runs = mutableListOf<DocumentGroup>()
    documents.forEach { document ->
        val day = Instant.ofEpochMilli(dateOf(document).toEpochMilliseconds()).atZone(zone).toLocalDate()
        val (kind, month) = when {
            day == today -> Group.TODAY to null
            day.isAfter(today.minusDays(7)) -> Group.WEEK to null
            else -> Group.EARLIER to YearMonth.from(day)
        }
        val last = runs.lastOrNull()
        if (last != null && last.kind == kind && last.month == month) {
            runs[runs.lastIndex] = last.copy(documents = last.documents + document)
        } else {
            runs += DocumentGroup(kind, month, listOf(document))
        }
    }
    runs
}

/**
 * One document, as the board's library card: its pages as a paper stack, the title, and a short line — the page
 * count and a time that suits the group (09:12 today, a weekday this week, a date before that). A document that is
 * still being read or failed says so under it; one that is done says nothing.
 *
  * A long press chooses it (and others, to merge or delete together), so the grid stays free of per-card buttons; a
  * screen
 * reader also gets Delete as an action.
 */
/**
 * The card's drag routing (FR-UX-014, see `routeLibraryCard`): a mouse press-and-drag drags the card, or the whole selection when the card
 * is selected; a touch drag drags the selection, and only from a selected card. A long press is not taken here: it selects, through the
 * card's click handling. The drag is started from the press, which is the only place the system takes one.
 */
@Composable
internal fun Modifier.libraryCardDrag(
    documentId: DocumentId,
    title: String,
    selected: Boolean,
    selection: () -> List<DocumentId>,
): Modifier {
    val source = LocalDragOutSource.current
    val view = LocalView.current
    val configuration = LocalViewConfiguration.current
    val paper = OsTheme.colors.paper.toArgb()
    var size by remember { mutableStateOf(IntSize.Zero) }
    val isSelected by rememberUpdatedState(selected)
    val chosen by rememberUpdatedState(selection)
    return this
        .onSizeChanged { size = it }
        .pointerInput(documentId, title, source) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                followPress(
                    down = down,
                    touchSlop = configuration.touchSlop,
                    longPressMillis = configuration.longPressTimeoutMillis,
                    insideOf = { true },
                    decide = { press ->
                        val ids = when (routeLibraryCard(press.pointer, press.gesture, isSelected)) {
                            LibraryCardRoute.DRAG_SELECTION -> (chosen() + documentId).distinct()
                            LibraryCardRoute.DRAG_DOCUMENT -> listOf(documentId)
                            LibraryCardRoute.SELECT, LibraryCardRoute.NONE -> emptyList()
                        }
                        val uris = ids.mapNotNull { source?.documentUri(it.value) }
                        if (uris.isNotEmpty()) {
                            startDragOut(view, uris, DRAG_OUT_DOCUMENT_MIME, title, size.width, size.height, paper)
                        }
                        // Never taken: the system owns a drag once it has started, and a press that stays is the click handling's.
                        false
                    },
                    onMove = { _, _ -> false },
                    onEnd = {},
                )
            }
        }
}

@Composable
private fun DocumentCard(
    document: Document,
    group: Group,
    selected: Boolean,
    onClick: () -> Unit,
    onSelect: () -> Unit,
    onTrash: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    /** The documents chosen now, read when a drag starts, so a drag of the selection carries all of them. */
    selection: () -> List<DocumentId> = { emptyList() },
) {
    // The interaction source is hoisted so the press scale and the stack's fan read the *same* press.
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val trashLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_delete)
    val selectLabel = stringResource(R.string.os_feature_library_impl_select_action)
    val openLabel = stringResource(R.string.os_feature_library_impl_import_open)
    // The right-click menu offers what a long press does (choose the card) and what the card's own actions do.
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    Box(
        modifier
            .fillMaxWidth()
            .pressScale(interaction)
            .osHoverTint(hovered)
            .osPointer(interaction)
            .onSecondaryClick { menuAt = it }
            // Dragged out of the app (FR-UX-014): a mouse drag, or a touch drag on a selected card. A long press selects, as before.
            .libraryCardDrag(documentId = document.id, title = document.title, selected = selected, selection = selection)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onLongClickLabel = selectLabel,
                onLongClick = onSelect,
                onClick = onClick,
            )
            .semantics {
                this.selected = selected
                customActions = listOf(
                    CustomAccessibilityAction(trashLabel) {
                        onTrash()
                        true
                    },
                )
            },
    ) {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PaperStack(
                pageCount = document.pageCount,
                interaction = interaction,
                // Living stacks (idea board 12): each leans its own way, fans when held, and wears its page count.
                tilt = stackTilt(document.id.value),
                count = document.pageCount,
                coverModifier = Modifier.osSharedElement(SharedKeys.cover(document.id.value)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, end = 8.dp)
                    .height(186.dp)
                    .then(
                        if (selected) {
                            Modifier.border(2.5.dp, OsTheme.colors.ink, RoundedCornerShape(6.dp))
                        } else {
                            Modifier
                        },
                    ),
            ) {
                // The first page, from the thumbnail file the pipeline wrote; white paper shows until it exists.
                PageThumbnail(
                    path = document.coverThumbPath,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                )
            }
            Column {
                Text(
                    text = document.title,
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = document.cardLine(group),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                when (document.processingState) {
                    ProcessingState.QUEUED, ProcessingState.PROCESSING -> ReadingLine(
                        text = stringResource(document.processingState.statusLabelRes()),
                    )

                    ProcessingState.FAILED -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(document.processingState.statusLabelRes()),
                            color = OsTheme.colors.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        // What failed is the text of some page or a render; the pipeline keeps whatever succeeded, so a
                        // retry starts where the last run stopped.
                        OsTextButton(
                            text = stringResource(R.string.os_feature_library_impl_retry_action),
                            onClick = onRetry,
                        )
                    }

                    else -> Unit
                }
            }
        }
        OsContextMenu(
            offset = menuAt,
            onDismiss = { menuAt = null },
            items = listOf(
                OsContextItem(label = openLabel, onClick = onClick),
                OsContextItem(label = selectLabel, onClick = onSelect),
                OsContextItem(label = trashLabel, onClick = onTrash),
            ),
        )
    }
}

/** The board's "Reading text" line: a short bar and the label, while the pipeline works on a document. */
@Composable
private fun ReadingLine(text: String) {
    Row(
        Modifier.padding(top = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(width = 56.dp, height = 3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(OsTheme.colors.outline),
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(0.64f)
                    .background(OsTheme.colors.inkFaint),
            )
        }
        Text(text = text, color = OsTheme.colors.inkFaint, style = AppType.metadata.copy(fontSize = 11.5.sp))
    }
}

/** "3 pages · 09:12": the page count and the time in the form the card's group calls for. */
@Composable
private fun Document.cardLine(group: Group): String {
    val pages = pluralStringResource(R.plurals.os_feature_library_impl_pages, pageCount, pageCount)
    val stamp = remember(updatedAt, group) {
        val time = Instant.ofEpochMilli(updatedAt.toEpochMilliseconds()).atZone(ZoneId.systemDefault())
        val pattern = when (group) {
            Group.TODAY -> "HH:mm"
            Group.WEEK -> "EEE"
            Group.EARLIER -> "d MMM"
        }
        // Resolved per call: the user can change the system language while the app runs.
        DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(time)
    }
    return stringResource(R.string.os_feature_library_impl_size_and_pages, pages, stamp)
}

/**
 * The search field that opens search (FR-LIB-007): the board's soft field, 48dp tall with 16dp corners. It is a
 * button rather than a text field; tapping it opens the search screen, which owns the query and the results.
 */
@Composable
private fun SearchField(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.os_feature_library_impl_search_hint)
    val description = stringResource(R.string.os_feature_library_impl_cd_search)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(OsTheme.colors.field)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = OsIcons.Search,
            contentDescription = null,
            tint = OsTheme.colors.inkFaint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
        )
    }
}

/**
 * The PDFs other apps shared with OpenScanner, under the documents (M3 3.2, FR-VWR-008): a name, when it was last opened, whether
 * it will open again, and a way to take it off the list. Tapping one opens it in the viewer, in place.
 */
@Composable
private fun OutsideRecentSection(
    recent: List<ExternalPdf>,
    onOpen: (String) -> Unit,
    onForget: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.os_feature_library_impl_outside_title),
            style = AppType.pageCounter,
            color = OsTheme.colors.inkMuted,
            maxLines = 1,
        )
        recent.forEach { file ->
            OutsideRow(file = file, onOpen = onOpen, onForget = onForget)
        }
    }
}

@Composable
private fun OutsideRow(
    file: ExternalPdf,
    onOpen: (String) -> Unit,
    onForget: (String) -> Unit,
) {
    val opened = remember(file.lastOpened) {
        DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(file.lastOpened))
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = { onOpen(file.uri) })
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = file.displayName,
                style = AppType.pageCounter,
                color = OsTheme.colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.os_feature_library_impl_outside_last_opened, opened),
                style = AppType.pageCounter,
                color = OsTheme.colors.inkMuted,
                maxLines = 1,
            )
            Text(
                text = stringResource(
                    if (file.readPersisted) {
                        R.string.os_feature_library_impl_outside_kept
                    } else {
                        R.string.os_feature_library_impl_outside_not_kept
                    },
                ),
                style = AppType.pageCounter,
                color = OsTheme.colors.inkMuted,
                maxLines = 1,
            )
        }
        OsIconButton(
            icon = OsIcons.Close,
            contentDescription = stringResource(R.string.os_feature_library_impl_outside_remove),
            onClick = { onForget(file.uri) },
        )
    }
}

/**
 * The resume card (FR-CAP-011): the unfinished scan's pages, "Unfinished scan", how many pages and from when, and a
 * chevron — the board's one glass card in the library. Tapping it resumes; the small cross discards the draft.
 *
 * The glass state is remembered per card rather than hoisted: the shell's shared state backs the dock, and two
 * sources for one blur would double the capture cost for no visual gain.
 */
@Composable
private fun ResumeCard(
    draft: Document,
    onResume: () -> Unit,
    onDiscard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val glassState = rememberGlassState()
    val since = remember(draft.updatedAt) {
        DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
            .format(Instant.ofEpochMilli(draft.updatedAt.toEpochMilliseconds()).atZone(ZoneId.systemDefault()))
    }
    GlassSurface(
        state = glassState,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onResume)
                .padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PaperStack(
                pageCount = draft.pageCount,
                modifier = Modifier.padding(top = 6.dp, end = 6.dp).size(width = 38.dp, height = 50.dp),
            ) {
                PageThumbnail(path = draft.coverThumbPath, contentDescription = null, modifier = Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.os_feature_library_impl_resume_title),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.os_feature_library_impl_resume_line,
                        draft.pageCount,
                        draft.pageCount,
                        since,
                    ),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp).tabular(),
                )
            }
            Icon(
                imageVector = OsIcons.ChevronRight,
                contentDescription = null,
                tint = OsTheme.colors.inkFaint,
                modifier = Modifier.size(20.dp),
            )
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = stringResource(R.string.os_feature_library_impl_cd_discard_draft),
                onClick = onDiscard,
                tint = OsTheme.colors.inkFaint,
                size = 44.dp,
            )
        }
    }
}
