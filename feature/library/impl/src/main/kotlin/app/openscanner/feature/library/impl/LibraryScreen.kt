// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.ButtonTone
import app.openscanner.core.designsystem.component.EmptyScene
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSkeletonChip
import app.openscanner.core.designsystem.component.OsSkeletonPageStack
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.UndoHost
import app.openscanner.core.designsystem.component.rememberDelayedLoading
import app.openscanner.core.designsystem.component.stackTilt
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.layout.LocalDockClearance
import app.openscanner.core.designsystem.layout.OsWindowClass
import app.openscanner.core.designsystem.layout.OsWindowLayout
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.KitId
import app.openscanner.core.model.LibrarySort
import app.openscanner.core.model.PersonId
import app.openscanner.core.model.SortKey
import app.openscanner.core.navigation.LocalDockHold
import app.openscanner.core.ui.DRAG_OUT_DOCUMENT_MIME
import app.openscanner.core.ui.LibraryCardRoute
import app.openscanner.core.ui.LocalDragOutSource
import app.openscanner.core.ui.OsCollapsedTitleBar
import app.openscanner.core.ui.OsGroupHeading
import app.openscanner.core.ui.OsLargeTitle
import app.openscanner.core.ui.followPress
import app.openscanner.core.ui.keyboard.OnShortcut
import app.openscanner.core.ui.keyboard.OsShortcut
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.routeLibraryCard
import app.openscanner.core.ui.startDragOut
import app.openscanner.core.ui.titleCollapse
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * The library's desk (FR-LIB-001, FR-LIB-005, FR-LIB-006, Milestone R R.5, plan L2 "the desk").
 *
 * The top is the title, Search and the library menu, then one row of chips (the sort, "All", and a chip per document type with its
 * count), the suggestions strip while some wait, and then the documents as a two-column contact sheet of real pages, grouped by month.
 * Everything that is not a document lives in the library menu sheet. Documents come from Room, so anything the pipeline or the camera
 * writes shows up here without an event bus (ARD 9).
 *
 * **The screen receives callbacks, not repositories (1.1-19 step 5).** Its ViewModel carries `@Inject`/`@ViewModelKey` and the graph
 * supplies it, so `osViewModel<LibraryViewModel>()` needs no lambda.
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
    /**
     * Opens the share sheet for the chosen documents, in the order chosen: one file, or one PDF (or a file each) for several (A10a-010).
     * Shares one selected document from the selection bar: the document's share sheet, not the system chooser (Milestone R, R.9 fix).
     */
    onShareDocuments: (List<DocumentId>) -> Unit = {},
    /** Opens the merge screen with the chosen documents, in the order chosen, when the selection holds a PDF (DF1-014). */
    onMergePdfs: (List<DocumentId>) -> Unit = {},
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
    /** Opens the suggestions inbox from the strip above the documents (Milestone R, R.5). */
    onOpenSuggestions: () -> Unit = {},
) {
    val viewModel = osViewModel<LibraryViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val recentOutside by viewModel.recentOutside.collectAsStateWithLifecycle()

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
    // The unfinished scan goes to Trash with Undo (Y1 + Y2), not purged: the snackbar names its pages.
    val discardedPages = state.discardedScan?.pageCount ?: 0
    val discardedMessage = pluralStringResource(R.plurals.os_feature_library_impl_scan_discarded, discardedPages, discardedPages)
    LaunchedEffect(state.discardedScan) {
        val scan = state.discardedScan ?: return@LaunchedEffect
        undoHost?.showUndo(discardedMessage, undoLabel) { viewModel.onAction(LibraryAction.UndoTrash(listOf(scan.id))) }
        viewModel.onAction(LibraryAction.DismissUndo)
    }
    val mergedMessage = state.justMerged?.let { pluralStringResource(R.plurals.os_feature_library_impl_merged, it, it) }
    LaunchedEffect(state.justMerged) {
        if (mergedMessage == null) return@LaunchedEffect
        undoHost?.showUndo(mergedMessage, undoLabel) { viewModel.onAction(LibraryAction.UndoMerge) }
        viewModel.onAction(LibraryAction.DismissMerge)
    }
    // A selection with a PDF in it is merged on the merge screen, which reads each document. The state is taken before the screen opens,
    // so coming back to the library does not open it again.
    LaunchedEffect(state.pdfMerge) {
        val ids = state.pdfMerge ?: return@LaunchedEffect
        viewModel.onAction(LibraryAction.PdfMergeOpened)
        onMergePdfs(ids)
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
    // Back leaves the selection first, then the folder it is in; only then does it leave the screen.
    BackHandler(enabled = state.selecting) { viewModel.onAction(LibraryAction.ClearSelection) }
    val parentFolder = state.breadcrumb.dropLast(1).lastOrNull()?.id
    BackHandler(enabled = !state.selecting && state.folder != null) {
        viewModel.onAction(LibraryAction.OpenFolder(parentFolder))
    }
    // While a selection is made the dock steps aside for the selection bar (R.4 fix): the shell reads this holder.
    val dockHold = LocalDockHold.current
    SideEffect { dockHold.held = state.selecting }
    DisposableEffect(dockHold) {
        onDispose { dockHold.held = false }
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
    val zone = remember { ZoneId.systemDefault() }
    val today = LocalDate.now(zone)
    val librarySize = remember(state.libraryBytes, context) {
        android.text.format.Formatter.formatShortFileSize(context, state.libraryBytes)
    }
    val title = stringResource(R.string.os_feature_library_impl_library_title)
    val loading = state.loading
    val showSkeleton = rememberDelayedLoading(loading)
    // The storage line of the library menu: "214 documents · 1.2 GB on this phone". At the top level both numbers are the whole
    // library's; inside a folder or under a filter the count is what is listed there.
    // The unfinished scan is drawn as a card, so it is counted with the documents the chip shows (R.5 fix).
    val shownCount = if (state.folder == null && !state.filtering) {
        deskCountOf(state.libraryCount, state.recoverableDraft)
    } else {
        state.total + state.pinned.size
    }
    // The cards the grid walks: the unpinned documents it lists (the total) and the unfinished scan's card, when there is one.
    val gridCount = state.total + if (state.recoverableDraft != null) 1 else 0
    val countLine = if (loading || shownCount == 0) {
        null
    } else {
        pluralStringResource(R.plurals.os_feature_library_impl_count_line, shownCount, shownCount, librarySize)
    }
    // The newest camera scan of the day wears the Continue button on its own stack (plan L2). It is the library's, so it is only marked at
    // the top level, and never while a filter narrows the list or a selection is made. An imported PDF is never one (R.5 fix).
    // The newest scan comes from the database, not the loaded window, so a sort by name or size does not hide it (library-organise #7).
    val latestId = remember(state.newestCameraScan, state.selecting, state.filtering, state.folder, today) {
        if (state.selecting || state.filtering || state.folder != null) {
            null
        } else {
            continueHereId(listOfNotNull(state.newestCameraScan), zone, today)
        }
    }
    val rows = remember(state.documents, state.sort, state.recoverableDraft, today, zone) {
        deskRows(
            documents = state.documents,
            sort = state.sort,
            today = today,
            zone = zone,
            draft = state.recoverableDraft,
        )
    }
    val monthRows = remember(rows) { rows.mapIndexedNotNull { index, row -> (row as? DeskRow.Month)?.let { index to it.month } } }
    val cardsUpTo = remember(rows) {
        var seen = 0
        IntArray(rows.size) { index ->
            if (rows[index] is DeskRow.Card) seen++
            seen
        }
    }
    val sharedRows = remember(state.sharedNames) {
        state.sharedNames.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(MAX_SHARED_ROWS)
    }
    val suggestionsShown = !loading && state.pendingSuggestions > 0
    val listLayout = state.layout == LibraryLayout.LIST
    val glass = rememberGlassState()
    val gridState = rememberLazyGridState()
    val collapse by gridState.titleCollapse()
    val scope = rememberCoroutineScope()
    // The items before the first row: the title, the chips, the strip, the same-name rows, Home, the crumbs and the pinned row.
    // The same-name titles are one block in the grid, however many of them there are (see "shared" below).
    val leading = 1 + 1 +
        (if (suggestionsShown) 1 else 0) +
        (if (!loading && sharedRows.isNotEmpty()) 1 else 0) +
        1 +
        (if (state.breadcrumb.isNotEmpty()) 1 else 0) +
        (if (state.pinned.isNotEmpty()) 1 else 0)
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
    // The month in view, for the solid bar: the last month heading at or above the first row on screen.
    val monthInView by remember(monthRows) {
        derivedStateOf {
            val first = (gridState.firstVisibleItemIndex - leading).coerceAtLeast(0)
            monthRows.lastOrNull { (index, _) -> index <= first }?.second ?: monthRows.firstOrNull()?.second
        }
    }
    // Of the documents the library holds, the last one on screen: "Library · 38 of 43".
    val shownOrdinal by remember(cardsUpTo) {
        derivedStateOf {
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val row = (lastVisible - leading).coerceIn(0, (cardsUpTo.size - 1).coerceAtLeast(0))
            if (cardsUpTo.isEmpty()) 0 else cardsUpTo[row]
        }
    }
    val dismissSheet = { viewModel.onAction(LibraryAction.DismissSheet) }
    val selectedDocuments = (state.documents + state.pinned).filter { it.id in state.selected }
    val railMonths = remember(monthRows) { monthRows.map { it.second }.distinct().take(MAX_RAIL_MONTHS) }
    // The camera is what scanning needs; the empty library says how to turn it on when it was refused (plan O2, Milestone R D11).
    val lifecycleOwner = LocalLifecycleOwner.current
    var cameraAllowed by remember { mutableStateOf(cameraPermitted(context)) }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) cameraAllowed = cameraPermitted(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val listLabel = stringResource(R.string.os_feature_library_impl_loading)
    // The columns follow the width of this pane, not of the window (FR-UX-008).
    // The last row clears the floating dock where one stands over the list (LocalDockClearance), and the navigation bar beneath it.
    val dockClearance = LocalDockClearance.current
    // The month rail is drawn on the end edge once the library spans two months, so the columns stop short of it (see RAIL_CLEARANCE).
    val railShown = railMonths.size >= 2 && !listLayout
    BoxWithConstraints(modifier.fillMaxSize()) {
        val columns = OsWindowLayout.libraryColumns(OsWindowClass.forWidth(maxWidth.value))
        LazyVerticalGrid(
            columns = GridCells.Fixed(if (listLayout) 1 else columns),
            state = gridState,
            modifier = Modifier.fillMaxSize().navigationBarsPadding().glassSource(glass),
            contentPadding = PaddingValues(
                start = 22.dp,
                end = if (railShown) RAIL_CLEARANCE else 22.dp,
                top = 0.dp,
                // The selection bar takes the dock's place while documents are chosen, and the dock's clearance is 0 then: the last
                // row sat under the bar and could not be scrolled out (N1).
                bottom = if (state.selecting) maxOf(dockClearance, SELECTION_BAR_ROOM) else dockClearance,
            ),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // The big title scrolls away with the list and collapses into the solid bar (plan L2): Search and the library menu sit beside it.
            item(key = "title", span = { GridItemSpan(maxLineSpan) }) {
                OsLargeTitle(
                    title = title,
                    trailing = {
                        LibraryTopActions(
                            onMenu = { viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.Menu)) },
                        )
                    },
                )
            }
            // The chips: the sort, "All" and each document type with its count. While loading, the chips are placeholders.
            item(key = "chips", span = { GridItemSpan(maxLineSpan) }) {
                if (loading) {
                    if (showSkeleton) {
                        // The loading label is read once, politely, as the skeleton appears (Milestone R, R.5).
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .semantics {
                                    liveRegion = LiveRegionMode.Polite
                                    contentDescription = listLabel
                                },
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OsSkeletonChip(width = 96.dp)
                            OsSkeletonChip(width = 72.dp)
                            OsSkeletonChip(width = 84.dp)
                        }
                    }
                } else {
                    DeskChipRow(
                        sortLabel = sortChipLabel(state.sort),
                        onSort = { viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.Filter)) },
                        total = deskCountOf(state.libraryCount, state.recoverableDraft),
                        counts = state.typeCounts,
                        selectedType = state.filter.type,
                        onType = { type -> viewModel.onAction(LibraryAction.ChangeFilter(state.filter.copy(type = type))) },
                    )
                }
            }
            if (suggestionsShown) {
                item(key = "suggestions", span = { GridItemSpan(maxLineSpan) }) {
                    SuggestionStrip(count = state.pendingSuggestions, onClick = onOpenSuggestions)
                }
            }
            // Titles more than one document shares: the link renames each from its first line, with one undo for the batch.
            // One block for all of them, so the grid's row spacing falls once and not between every line.
            if (!loading && sharedRows.isNotEmpty()) {
                item(key = "shared", span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        sharedRows.forEach { (sharedTitle, count) ->
                            SharedNameRow(
                                title = sharedTitle,
                                count = count,
                                onRename = { viewModel.onAction(LibraryAction.RenameShared(sharedTitle)) },
                            )
                        }
                    }
                }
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
                    Column {
                        Breadcrumb(crumbs = state.breadcrumb, onOpen = { viewModel.onAction(LibraryAction.OpenFolder(it)) })
                        // A filter reaches every folder, so under a folder's crumbs the grid can list matches from elsewhere; say so.
                        if (state.filtering) {
                            Text(
                                text = stringResource(R.string.os_feature_library_impl_filter_all_folders),
                                color = OsTheme.colors.inkFaint,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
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
            if (loading) {
                // Skeleton stacks in the real grid, leaning with the same tilt as the cards they stand for (plan L2 rule 2).
                if (showSkeleton) {
                    items(count = SKELETON_CARDS, key = { "skeleton-$it" }) { index ->
                        OsSkeletonPageStack(
                            modifier = Modifier.fillMaxWidth(DESK_SKELETON_WIDTH),
                            tilt = stackTilt("skeleton-$index"),
                        )
                    }
                }
            } else if (state.isEmpty) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    Column(
                        Modifier.fillMaxWidth().padding(top = if (cameraAllowed) 32.dp else 0.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // Without the camera the way out is Settings, so it takes the button's place, and the scene gives up its
                        // room for the longer words: below the scene the button sat under the dock (critique 2026-10-26).
                        OsEmptyState(
                            title = stringResource(R.string.os_feature_library_impl_empty_title),
                            scene = if (cameraAllowed) EmptyScene.LIBRARY else null,
                            message = stringResource(
                                if (cameraAllowed) {
                                    R.string.os_feature_library_impl_empty_message
                                } else {
                                    R.string.os_feature_library_impl_camera_off
                                },
                            ),
                            action = {
                                if (cameraAllowed) {
                                    OsPrimaryButton(
                                        text = stringResource(R.string.os_feature_library_impl_scan_action),
                                        onClick = onScan,
                                        // Ink: the orb docked below is this screen's one Saffron thing (1.2-06).
                                        tone = ButtonTone.INK,
                                    )
                                } else {
                                    OsPrimaryButton(
                                        text = stringResource(R.string.os_feature_library_impl_camera_settings),
                                        onClick = { context.startActivity(appSettingsIntent(context.packageName)) },
                                        tone = ButtonTone.INK,
                                    )
                                }
                            },
                        )
                    }
                }
            } else if (state.documents.isEmpty() && state.pinned.isEmpty() && state.subfolders.isEmpty() && rows.isEmpty()) {
                item(key = "nomatch", span = { GridItemSpan(maxLineSpan) }) {
                    // A folder with nothing in it says so; "Nothing matches these filters" is for a list that a filter narrowed.
                    Text(
                        text = stringResource(
                            if (state.folder != null && !state.filtering) {
                                R.string.os_feature_library_impl_folder_empty
                            } else {
                                R.string.os_feature_library_impl_nothing_matches
                            },
                        ),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 24.dp),
                    )
                }
            }
            if (!loading) {
                items(
                    count = rows.size,
                    key = { rows[it].key },
                    span = { index ->
                        val row = rows[index]
                        GridItemSpan(if (row is DeskRow.Card && !listLayout) 1 else maxLineSpan)
                    },
                    contentType = { index ->
                        when (rows[index]) {
                            is DeskRow.Card -> if (listLayout) "row" else "card"
                            else -> "heading"
                        }
                    },
                ) { index ->
                    when (val row = rows[index]) {
                        is DeskRow.Month -> {
                            OsGroupHeading(text = monthTitle(row.month), count = row.count)
                        }

                        is DeskRow.Heading -> {
                            OsGroupHeading(
                                text = stringResource(
                                    if (row.kind ==
                                        DeskHeading.TODAY
                                    )
                                        R.string.os_feature_library_impl_group_today
                                    else
                                        R.string.os_feature_library_impl_group_week,
                                ),
                                count = row.count,
                            )
                        }

                        is DeskRow.Card -> {
                            val document = row.document
                            val toggle = { viewModel.onAction(LibraryAction.ToggleSelected(document.id)) }
                            // While choosing, a tap chooses; otherwise it opens. A long press always chooses.
                            val isDraft = document.id == state.recoverableDraft?.id
                            val open: () -> Unit = when {
                                state.selecting -> toggle
                                isDraft -> ({ onResumeDraft(document.id) })
                                else -> ({ onOpenDocument(document.id) })
                            }
                            val isLatest = document.id == latestId
                            if (listLayout) {
                                DocumentListRow(
                                    document = document,
                                    line = listLine(document, today, zone),
                                    selected = document.id in state.selected,
                                    onClick = open,
                                    onLongClick = toggle,
                                    modifier = Modifier,
                                    selection = { state.selected.toList() },
                                )
                            } else {
                                DeskCard(
                                    document = document,
                                    today = today,
                                    zone = zone,
                                    selected = document.id in state.selected,
                                    onClick = open,
                                    onSelect = toggle,
                                    onTrash = { viewModel.onAction(LibraryAction.TrashDocument(document.id)) },
                                    onRetry = { viewModel.onAction(LibraryAction.Retry(document.id)) },
                                    sharedCount = state.sharedNames[document.title.trim()]?.takeIf { !isDraft },
                                    continueHere = isLatest,
                                    unfinished = isDraft,
                                    onContinue = if (isLatest || isDraft) open else null,
                                    onAddPages = if (isLatest) ({ onResumeDraft(document.id) }) else null,
                                    onDiscard = if (isDraft) ({ viewModel.onAction(LibraryAction.DiscardDraft(document.id)) }) else null,
                                    selection = { state.selected.toList() },
                                )
                            }
                        }
                    }
                }
            }
        }
        // Read inside the bar, not here, so a scroll that moves the month or the position recomposes only the bar (library-organise #15).
        CollapsedLibraryBar(
            title = title,
            // The bar's "N of M": M is the cards the grid walks (the unpinned documents and the unfinished scan's card), the same set N
            // counts, so the last card reads "40 of 40" rather than counting pinned documents that no card stands for (R09b-021).
            shownCount = gridCount,
            monthInView = { monthInView },
            shownOrdinal = { shownOrdinal },
            collapse = { collapse },
            glass = glass,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        // The month rail on the end edge, once the library spans two months or more (plan L2).
        if (railShown) {
            MonthRail(
                months = railMonths,
                current = monthInView,
                onJump = { month ->
                    val index = monthRows.firstOrNull { it.second == month }?.first ?: return@MonthRail
                    scope.launch { gridState.scrollToItem(leading + index) }
                },
                glass = glass,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 4.dp),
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
                onShare = {
                    // The share sheet takes the selection in the order it was chosen: one document, or several as one PDF by default (A10a-010).
                    val chosen = state.selected
                    if (chosen.isNotEmpty()) {
                        viewModel.onAction(LibraryAction.ClearSelection)
                        onShareDocuments(chosen)
                    }
                },
                onPin = { viewModel.onAction(LibraryAction.PinSelection(pinned = !selectedDocuments.all { it.pinned })) },
                onColor = { viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.Colour)) },
                onMerge = { viewModel.onAction(LibraryAction.MergeSelected) },
                onRecipe = onRunRecipe?.let { run -> { run(state.selected) } },
                onTrash = { viewModel.onAction(LibraryAction.TrashSelected) },
                // The dock steps aside while this bar is up, so the bar takes its bottom edge (R.4 fix).
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            )
        }
    }

    when (val sheet = state.sheet) {
        LibrarySheet.Menu -> LibraryMenuSheet(
            storage = countLine,
            trashCount = state.trashCount,
            outsideCount = recentOutside.size,
            folders = state.subfolders,
            grid = !listLayout,
            onImport = {
                dismissSheet()
                onImport()
            },
            onTrash = {
                dismissSheet()
                onOpenTrash()
            },
            onOutside = { viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.Outside)) },
            onSelect = {
                dismissSheet()
                viewModel.onAction(LibraryAction.BeginChoosing)
            },
            onOpenFolder = { folder ->
                dismissSheet()
                viewModel.onAction(LibraryAction.OpenFolder(folder))
            },
            onRenameFolder = { folder -> viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.RenameFolder(folder))) },
            onDeleteFolder = { folder -> viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.DeleteFolder(folder))) },
            onMoveFolder = { folder -> viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.MoveFolder(folder))) },
            onNewFolder = { viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.NewFolder)) },
            onToggleLayout = {
                dismissSheet()
                viewModel.onAction(LibraryAction.ChangeLayout(if (listLayout) LibraryLayout.GRID else LibraryLayout.LIST))
            },
            onDismiss = dismissSheet,
        )

        LibrarySheet.Outside -> OutsideSheet(
            recent = recentOutside,
            onOpen = { uri ->
                dismissSheet()
                onOpenOutside(uri)
            },
            onForget = { viewModel.forgetOutside(it) },
            onDismiss = dismissSheet,
        )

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
            onDelete = { viewModel.onAction(LibraryAction.DeleteTag(it)) },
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

        is LibrarySheet.MoveFolder -> FolderPickerSheet(
            folders = state.folders,
            current = sheet.folder.parentId,
            exclude = sheet.folder.id,
            onPick = { viewModel.onAction(LibraryAction.MoveFolder(sheet.folder.id, it)) },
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

/** The most months the rail lists, newest first; a library older than that is reached by search and the sort. */
private const val MAX_RAIL_MONTHS = 12

/** The most same-name titles the desk offers to rename in one go; the rest are not offered for renaming here. */
private const val MAX_SHARED_ROWS = 2

/** Skeleton stacks drawn while the library loads: enough to fill the first screen. */
private const val SKELETON_CARDS = 6

/** The end inset of the grid while the month rail is drawn: the rail's 48 dp, its 4 dp from the edge, and air between it and the cards. */
private val RAIL_CLEARANCE = 60.dp

/** How far the selection bar (a 56 dp glass row and its 12 dp margin) reaches above the navigation bar, with a little air. */
private val SELECTION_BAR_ROOM = 80.dp

/** A skeleton stack's share of its cell, the same as a real stack's. */
private const val DESK_SKELETON_WIDTH = 0.92f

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
        NoticeKind.RENAMED -> pluralStringResource(R.plurals.os_feature_library_impl_renamed, count, count)
        NoticeKind.FOLDER_DELETED -> stringResource(R.string.os_feature_library_impl_notice_folder_deleted)
        NoticeKind.FOLDER_CREATED -> stringResource(R.string.os_feature_library_impl_notice_folder_created)
        NoticeKind.FOLDER_MOVED -> stringResource(R.string.os_feature_library_impl_notice_folder_moved)
        NoticeKind.TAG_DELETED -> stringResource(R.string.os_feature_library_impl_notice_tag_deleted)
        NoticeKind.FAILED -> stringResource(R.string.os_feature_library_impl_notice_failed)
    }
}

/**
 * The bar that takes the large title's place once it scrolls away: the month in view and the person's place in the library. The month
 * and the position change as the grid scrolls, so they are read here, in this bar's own composition, and the screen is not recomposed.
 */
@Composable
private fun CollapsedLibraryBar(
    title: String,
    shownCount: Int,
    monthInView: () -> YearMonth?,
    shownOrdinal: () -> Int,
    collapse: () -> Float,
    glass: GlassState,
    modifier: Modifier,
) {
    if (collapse() <= 0f) return
    val month = monthInView()
    OsCollapsedTitleBar(
        title = month?.let { monthTitle(it) } ?: title,
        subtitle = if (month == null) null else stringResource(R.string.os_feature_library_impl_month_count, shownOrdinal(), shownCount),
        collapse = collapse,
        glassState = glass,
        modifier = modifier,
    )
}

/**
 * The icon at the title's end: the library menu, which holds everything that is not a document. Search is Find's, a dock stop away,
 * so the Library does not repeat its magnifier. The button is 48 dp.
 */
@Composable
private fun LibraryTopActions(onMenu: () -> Unit) {
    // Searching is Find's, a dock stop away, so the Library's own magnifier is not repeated here (critique 2026-10-26).
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        OsIconButton(
            icon = OsIcons.More,
            contentDescription = stringResource(R.string.os_feature_library_impl_menu_title),
            onClick = onMenu,
        )
    }
}

/**
 * The line over the same-name documents: "3 share the name “Scan”" and Rename at the row's end (Milestone R, R.5). Rename gives each the first line of its text
 * as its name, with one undo for the batch.
 */
@Composable
private fun SharedNameRow(title: String, count: Int, onRename: () -> Unit) {
    val text = pluralStringResource(R.plurals.os_feature_library_impl_same_name_titled, count, count, title)
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall.tabular(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // The line takes the row and Rename stands at its end, so the Renames of several lines are in one column. Wrapped
            // round its words with a dot after them, each Rename stood wherever its line's title ended (round 4).
            modifier = Modifier.weight(1f),
        )
        OsTextButton(
            text = stringResource(R.string.os_feature_library_impl_rename_from_text),
            onClick = onRename,
        )
    }
}

/** The sort chip's words: "Newest" or "Oldest" for a date order, else the order's own name. */
@Composable
private fun sortChipLabel(sort: LibrarySort): String = when (sort.key) {
    SortKey.MODIFIED, SortKey.CREATED -> stringResource(
        if (sort.descending) R.string.os_feature_library_impl_sort_newest else R.string.os_feature_library_impl_sort_oldest,
    )

    else -> stringResource(sort.key.labelRes())
}

/** A list row's line: "3 pages · 09:12", or for a sensitive document its source app and date (the owner's answer). */
@Composable
private fun listLine(document: Document, today: LocalDate, zone: ZoneId): String {
    val pages = pluralStringResource(R.plurals.os_feature_library_impl_pages, document.pageCount, document.pageCount)
    return if (document.sensitive) {
        listOfNotNull(
            document.sourceApp?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.os_feature_library_impl_from_app, it) },
            deskDayAndTime(document.updatedAt, zone),
        ).joinToString(" · ")
    } else {
        stringResource(R.string.os_feature_library_impl_size_and_pages, pages, deskStamp(document.updatedAt, today, zone))
    }
}

/** Whether the app may use the camera now (plan O2: an empty library says how to turn it on when this is refused). */
private fun cameraPermitted(context: android.content.Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/** The system's page for this app, where the camera permission is turned on. The app changes no setting itself. */
private fun appSettingsIntent(packageName: String): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/**
 * The library's pointer and drag routing for one card (FR-UX-014, see `routeLibraryCard`): a mouse press-and-drag drags the card, or the
 * whole selection when the card is selected; a touch drag drags the selection, and only from a selected card. A long press is not taken
 * here: it selects, through the card's click handling. The drag is started from the press, which is the only place the system takes one.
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
