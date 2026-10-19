// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import android.content.ActivityNotFoundException
import android.content.ClipData
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import app.openscanner.core.domain.fields.CustomFieldDef
import app.openscanner.core.domain.fields.CustomFieldValue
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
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
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.component.StatusBadge
import app.openscanner.core.designsystem.component.UndoHost
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.ui.OsContextItem
import app.openscanner.core.ui.OsContextMenu
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.motion.SharedKeys
import app.openscanner.core.designsystem.motion.osSharedElement
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.HapticCue
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.rememberOsHaptics
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.extract.DocumentFields
import app.openscanner.core.domain.extract.ExtractedField
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.stack.SeparatorReader
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.StorageBreakdown
import app.openscanner.core.ui.DRAG_OUT_PAGE_MIME
import app.openscanner.core.ui.LocalDragOutSource
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.PageRoute
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.followPress
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.routePage
import app.openscanner.core.ui.startDragOut
import app.openscanner.core.ui.processingStateLabel
import app.openscanner.feature.document.impl.proactive.ProactiveSectionHost
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt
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
    /** More pages from the camera, from the board's Add tile. */
    onAddPages: () -> Unit = {},
    /** Opens the document's notes, voice notes and linked documents, from the details sheet (M2 6.6, FR-LIB-014). */
    onOpenNotes: (DocumentId) -> Unit = {},
    /** The document's files by kind, read when the details sheet opens (M2 6.6, FR-LIB-013). */
    breakdownOf: suspend (DocumentId) -> StorageBreakdown = { StorageBreakdown.Empty },
    /** Opens another document, from the "See also", duplicate and linked lists in the details sheet (M6 6.3). */
    onOpenDocument: (String) -> Unit = {},
    undoHost: UndoHost? = null,
    /** The tools that apply to this document, for the overflow menu. Empty shows none. */
    tools: List<DocumentTool> = emptyList(),
    /** Opens the screen a chosen tool goes to. */
    onOpenTool: (NavKey) -> Unit = {},
) {
    val viewModel = osAssistedViewModel<DocumentViewModel>(
        key = "document-${documentId.value}",
        extras = documentId.asCreationExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    // The document's files by kind, read each time the details sheet opens, so the sheet shows what is on disk now.
    val storage by androidx.compose.runtime.produceState<StorageBreakdown?>(
        initialValue = null,
        documentId,
        state.detailsVisible,
    ) {
        value = if (state.detailsVisible) breakdownOf(documentId) else null
    }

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
    val trashedMessage = stringResource(R.string.os_feature_document_impl_trashed)
    // A deleted document goes to the trash and the screen closes; the undo is offered on the screen behind (FR-UX-005).
    val trashWithUndo: () -> Unit = {
        viewModel.onAction(DocumentAction.TrashDocument)
        undoHost?.showUndo(trashedMessage, undoLabel) { viewModel.restoreFromTrash() }
        onBack()
    }

    LaunchedEffect(pendingUndo) {
        val message = pendingUndo ?: return@LaunchedEffect
        undoHost?.showUndo(message, undoLabel) { viewModel.onAction(DocumentAction.UndoDelete) }
        pendingUndo = null
    }

    val glass = rememberGlassState()
    val currentPage = state.pages.getOrNull(state.currentPageIndex)
    // The board's "Text on page 1": the current page's recognised text, re-read whenever the page or its text changes.
    val pageText by androidx.compose.runtime.produceState<String?>(
        null,
        currentPage?.id,
        currentPage?.recipe,
        state.document?.processingState,
    ) {
        value = if (currentPage == null) null else viewModel.currentPageText()
    }
    val copyText: () -> Unit = {
        scope.launch {
            val text = viewModel.currentPageText()
            if (text.isBlank()) {
                undoHost?.show(noTextMessage)
            } else {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("OpenScanner", text)))
                undoHost?.show(copiedMessage)
            }
        }
    }
    val gridState = rememberLazyGridState()
    var dragging by remember { mutableStateOf<PageId?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    // Pages with weight (idea board 23): where the held page would land if it were let go now, so the others can step
    // aside before the drop rather than jump after it. -1 while nothing is held.
    var dragTarget by remember { mutableIntStateOf(-1) }
    var dragFrom by remember { mutableIntStateOf(-1) }
    val haptics = rememberOsHaptics()
    // The order changes when the move lands; until then the stepped-aside pages keep their places.
    LaunchedEffect(state.pages.map { it.id }) {
        if (dragging == null) {
            dragTarget = -1
            dragFrom = -1
        }
    }
    // The pages deal out from the cover when the document opens (idea board 25): one beat each, once.
    val dealMotion = OsTheme.motion.animationsEnabled
    val deal = remember { Animatable(if (dealMotion) 0f else 1f) }
    LaunchedEffect(state.pages.isNotEmpty()) {
        if (state.pages.isNotEmpty() && deal.value < 1f) {
            deal.animateTo(1f, tween(DEAL_MILLIS + DEAL_STAGGER_MILLIS * minOf(state.pages.size, DEAL_MAX_STEPS)))
        }
    }

    Box(modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .glassSource(glass)
                .statusBarsPadding(),
        ) {
            if (state.selectionMode) {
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
            } else {
                // The board's top row: back on the left, the quiet actions on the right.
                Row(
                    Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OsIconButton(
                        icon = OsIcons.Back,
                        contentDescription = stringResource(R.string.os_feature_document_impl_cd_back),
                        onClick = onBack,
                    )
                    Spacer(Modifier.weight(1f))
                    OsTextButton(
                        text = stringResource(R.string.os_feature_document_impl_details),
                        onClick = { viewModel.onAction(DocumentAction.ToggleDetails) },
                    )
                    if (currentPage != null) {
                        OsTextButton(
                            text = stringResource(R.string.os_feature_document_impl_action_edit),
                            onClick = { onEdit(currentPage.id.value) },
                        )
                    }
                    if (tools.isNotEmpty()) {
                        var toolsOpen by remember { mutableStateOf(false) }
                        Box {
                            OsIconButton(
                                icon = OsIcons.More,
                                contentDescription = stringResource(R.string.os_feature_document_impl_cd_tools),
                                onClick = { toolsOpen = true },
                            )
                            OsContextMenu(
                                offset = if (toolsOpen) Offset.Zero else null,
                                onDismiss = { toolsOpen = false },
                                items = tools.map { tool ->
                                    OsContextItem(
                                        label = stringResource(tool.action.labelRes),
                                        onClick = { onOpenTool(tool.destination) },
                                    )
                                },
                            )
                        }
                    }
                }
            }

            // The grid's area in the window: a mouse drag that leaves it drags a page out of the app (FR-UX-014).
            var gridBounds by remember { mutableStateOf<Rect?>(null) }
            val dragSource = LocalDragOutSource.current
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(PAGE_COLUMNS),
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { gridBounds = it.boundsInRoot() },
                // Room for the floating action dock.
                contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 6.dp, bottom = 132.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item(key = "title", span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        Text(
                            text = state.document?.title ?: stringResource(R.string.os_feature_document_impl_title),
                            color = OsTheme.colors.ink,
                            style = MaterialTheme.typography.headlineMedium,
                            modifier = Modifier
                                .semantics { heading() }
                                .clickable(role = Role.Button) { viewModel.onAction(DocumentAction.ShowRename) },
                        )
                        state.document?.let { document ->
                            Text(
                                text = documentMetadataLine(document, state.pages.size),
                                color = OsTheme.colors.inkFaint,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.5.sp).tabular(),
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                        DocumentChips(
                            searchable = !pageText.isNullOrBlank(),
                            evidence = state.document?.docType == DocumentType.EVIDENCE,
                            table = state.document?.docType == DocumentType.TABLE && currentPage != null,
                            onVerify = onVerify,
                            onOpenTable = { currentPage?.let { onOpenTable(it.id.value) } },
                        )
                    }
                }
                if (state.pages.isEmpty() && !state.loading) {
                    item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                        OsEmptyState(
                            title = stringResource(R.string.os_feature_document_impl_empty_title),
                            art = PaperCutArt.PAGE,
                            message = stringResource(R.string.os_feature_document_impl_empty_message),
                        )
                    }
                }
                itemsIndexed(
                    items = state.pages,
                    key = { _, page -> page.id.value },
                    contentType = { _, _ -> "page" },
                ) { index, page ->
                    val isDragged = dragging == page.id
                    // The pages between the held one and where it would land shift one place toward its old slot.
                    val stepTo = when {
                        dragFrom < 0 || dragTarget < 0 || isDragged -> index
                        index in (dragFrom + 1)..dragTarget -> index - 1
                        index in dragTarget until dragFrom -> index + 1
                        else -> index
                    }
                    val shift by animateOffsetAsState(
                        targetValue = if (stepTo == index) {
                            Offset.Zero
                        } else {
                            slotDelta(gridState, from = index + 1, to = stepTo + 1)
                        },
                        animationSpec = spring(dampingRatio = 0.62f, stiffness = 520f),
                        label = "pageStep",
                    )
                    PageCell(
                        page = page,
                        position = index,
                        total = state.pages.size,
                        pageUri = { dragSource?.pageUri(documentId.value, page.id.value) },
                        gridRect = { gridBounds },
                        isCurrent = index == state.currentPageIndex,
                        isSelected = page.id in state.selected,
                        retake = page.id in state.retake,
                        isDragged = isDragged,
                        dragOffset = if (isDragged) dragOffset else shift,
                        selectionMode = state.selectionMode,
                        // The first page is the cover the library card grows into (idea board 25).
                        coverKey = if (index == 0) state.document?.id?.value else null,
                        deal = { dealFraction(deal.value, index) },
                        dealFrom = { slotDelta(gridState, from = index + 1, to = 1) },
                        modifier = Modifier
                            .zIndex(if (isDragged) 2f else 0f)
                            .animateItem(fadeInSpec = null, fadeOutSpec = null),
                        onOpen = {
                            // The first tap shows the page's text below; a second opens it for editing.
                            if (index == state.currentPageIndex) {
                                onEdit(page.id.value)
                            } else {
                                viewModel.onAction(DocumentAction.GoToPage(index))
                            }
                        },
                        onToggle = { viewModel.onAction(DocumentAction.ToggleSelection(page.id)) },
                        onDragStart = {
                            dragging = page.id
                            dragOffset = Offset.Zero
                            dragFrom = index
                            dragTarget = index
                            haptics.perform(HapticCue.SNAP)
                        },
                        onDrag = { delta ->
                            dragOffset += delta
                            val to =
                                dropIndex(gridState, from = index + 1, offset = dragOffset, pages = state.pages.size) -
                                    1
                            if (to != dragTarget && to >= 0) {
                                dragTarget = to
                                haptics.perform(HapticCue.SNAP)
                            }
                        },
                        onDragEnd = { cancelled ->
                            // The grid's first item is the title, so a page's item index is its position plus one.
                            val from = index + 1
                            val info = gridState.layoutInfo.visibleItemsInfo
                            val self = info.firstOrNull { it.index == from }
                            if (self != null && !PageReorder.isTap(dragOffset.x, dragOffset.y, TAP_SLOP_PX)) {
                                val cells = info
                                    .filter { it.index in 1..state.pages.size }
                                    .map {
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
                                if (to != from) {
                                    haptics.perform(HapticCue.DROP)
                                    viewModel.onAction(DocumentAction.MovePage(page.id, to - from))
                                } else {
                                    dragTarget = -1
                                    dragFrom = -1
                                }
                            } else {
                                if (!cancelled) viewModel.onAction(DocumentAction.ToggleSelection(page.id))
                                dragTarget = -1
                                dragFrom = -1
                            }
                            dragging = null
                            dragOffset = Offset.Zero
                        },
                        onMove = { delta -> viewModel.onAction(DocumentAction.MovePage(page.id, delta)) },
                        onRotate = { viewModel.onAction(DocumentAction.RotatePage(page.id, 90)) },
                    )
                }
                if (state.pages.isNotEmpty()) {
                    item(key = "add") { AddPageCell(onClick = onAddPages) }
                    item(key = "text", span = { GridItemSpan(maxLineSpan) }) {
                        PageTextCard(
                            pageNumber = state.currentPageIndex + 1,
                            text = pageText,
                            onCopy = copyText,
                            onOpen = { currentPage?.let { onReadText(it.id.value) } },
                        )
                    }
                }
            }
        }

        // The board's floating action dock: Share (the screen's one accent), then Edit, Copy text and Delete. It gives way
        // to the selection bar while pages are selected, so "Delete" never has two meanings at once.
        if (!state.selectionMode && state.pages.isNotEmpty()) {
            DocumentActionDock(
                glass = glass,
                onShare = onShare,
                onEdit = { currentPage?.let { onEdit(it.id.value) } },
                onCopyText = copyText,
                onDelete = trashWithUndo,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            )
        }
    }

    val splitTitle = stringResource(R.string.os_feature_document_impl_split_part_title)
    // Cut into parts, this document is the first of them and stays on screen, with the notice and its undo (1.16-04).
    if (state.detailsVisible) {
        state.document?.let { document ->
            DetailsSheet(
                document = document,
                extracted = state.extractedFields,
                customFields = state.customFields,
                customValues = state.customValues,
                onSaveField = { fieldId, value -> viewModel.onAction(DocumentAction.SaveField(fieldId, value)) },
                onClearField = { fieldId -> viewModel.onAction(DocumentAction.ClearField(fieldId)) },
                onOpenPage = { index ->
                    viewModel.onAction(DocumentAction.DismissDetails)
                    viewModel.onAction(DocumentAction.GoToPage(index))
                },
                onOpenNotes = {
                    viewModel.onAction(DocumentAction.DismissDetails)
                    onOpenNotes(document.id)
                },
                storage = storage,
                onRename = { viewModel.onAction(DocumentAction.ShowRename) },
                onFields = { viewModel.onAction(DocumentAction.ShowFields) },
                onMerge = { viewModel.onAction(DocumentAction.ShowMove(merge = true)) },
                onSplit = { viewModel.onAction(DocumentAction.SplitAtSeparators(splitTitle)) },
                onInsertFile = {
                    viewModel.onAction(DocumentAction.DismissDetails)
                    onInsertFile()
                },
                onDelete = {
                    viewModel.onAction(DocumentAction.DismissDetails)
                    trashWithUndo()
                },
                onColor = { viewModel.onAction(DocumentAction.SetColor(it)) },
                onDismiss = { viewModel.onAction(DocumentAction.DismissDetails) },
                proactive = {
                    ProactiveSectionHost(
                        documentId = documentId,
                        onOpenDocument = { target -> onOpenDocument(target.value) },
                        onMessage = { message -> undoHost?.show(message) },
                    )
                },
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
private fun documentMetadataLine(document: Document, pageCount: Int): String {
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

/** The bar that replaces the header while pages are selected. */
@Composable
internal fun SelectionBar(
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
            .horizontalScroll(rememberScrollState())
            .padding(start = 6.dp, end = 20.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Leaving the selection comes first, beside the count, so it never scrolls off with the chips.
        OsIconButton(
            icon = OsIcons.Close,
            contentDescription = stringResource(
                app.openscanner.core.ui.R.string.os_core_ui_action_clear_selection,
            ),
            onClick = { onAction(DocumentAction.ClearSelection) },
        )
        Text(
            text = selectedIds.size.toString(),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(end = 12.dp),
        )
        OsChip(
            // Every selected page turns, so the chip does not say "this page".
            text = stringResource(R.string.os_feature_document_impl_rotate_pages),
            onClick = { selectedIds.forEach { onAction(DocumentAction.RotatePage(it, 90)) } },
        )
        Spacer(Modifier.width(8.dp))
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
            icon = OsIcons.Delete,
            contentDescription = stringResource(
                app.openscanner.core.ui.R.string.os_core_ui_action_delete,
            ),
            onClick = {
                onDeleted(selectedIds.size)
                onAction(DocumentAction.DeleteSelected)
            },
        )
    }
}

/**
 * The board's chips under the title: "Searchable text" once the page has been read, and the doors an evidence or a table
 * document has into its own screen.
 */
@Composable
private fun DocumentChips(
    searchable: Boolean,
    evidence: Boolean,
    table: Boolean,
    onVerify: () -> Unit,
    onOpenTable: () -> Unit,
) {
    if (!searchable && !evidence && !table) return
    Row(
        Modifier
            .padding(top = 14.dp)
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (searchable) {
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_searchable),
                leading = OsIcons.Check,
                onClick = {},
                enabled = false,
            )
        }
        if (evidence) {
            OsChip(text = stringResource(R.string.os_feature_document_impl_verify_open), onClick = onVerify)
        }
        if (table) {
            OsChip(text = stringResource(R.string.os_feature_document_impl_table_open), onClick = onOpenTable)
        }
    }
}

/**
 * One page of the grid, as the board draws it: the page itself with its shadow and its number under it, the page the text
 * card shows ringed in ink. A tap shows that page's text, a second tap opens it in the editor, a long press selects it and
 * a long press that moves drags it to a new place. Rotate and the moves are also accessibility actions, so nothing here
 * needs a gesture that has no other way in.
 */
@Composable
private fun PageCell(
    page: Page,
    position: Int,
    total: Int,
    isCurrent: Boolean,
    isSelected: Boolean,
    isDragged: Boolean,
    dragOffset: Offset,
    modifier: Modifier = Modifier,
    /** The page reads badly: a small warning mark on its corner, and said to a screen reader (1.21-01). */
    retake: Boolean = false,
    selectionMode: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: (cancelled: Boolean) -> Unit,
    onMove: (Int) -> Unit,
    onRotate: () -> Unit,
    /** The document's id on its first page, which is the cover that travels from the library; null on the others. */
    coverKey: String? = null,
    /** How far this page has dealt out from the cover, 0 to 1; read in the draw phase. */
    deal: () -> Float = { 1f },
    /** Where the cover's cell is from this one, for the deal to start from. */
    dealFrom: () -> Offset = { Offset.Zero },
    /** A URI for this page's picture, for dragging it out of the app; null when none can be made (FR-UX-014). */
    pageUri: () -> Uri? = { null },
    /** The page grid's area in the window, read while a mouse drag is routed; null means the grid is not measured yet. */
    gridRect: () -> Rect? = { null },
) {
    val motion = OsTheme.motion.animationsEnabled
    val view = LocalView.current
    val viewConfiguration = LocalViewConfiguration.current
    val paper = OsTheme.colors.paper.toArgb()
    val dragLabel = stringResource(R.string.os_feature_document_impl_cd_page, position + 1)
    var thumbCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var thumbSize by remember { mutableStateOf(IntSize.Zero) }
    val lift by animateFloatAsState(
        targetValue = if (isDragged && motion) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 480f),
        label = "pageLift",
    )
    val pageDescription = stringResource(R.string.os_feature_document_impl_cd_page, position + 1) +
        if (retake) ", " + stringResource(R.string.os_feature_document_impl_retake_suggested) else ""
    val rotateLabel = stringResource(R.string.os_feature_document_impl_cd_rotate)
    val earlierLabel = stringResource(R.string.os_feature_document_impl_move_left)
    val laterLabel = stringResource(R.string.os_feature_document_impl_move_right)
    val shape = RoundedCornerShape(4.dp)
    Column(
        modifier.graphicsLayer {
            // Dealing out: from the cover's place, small and turned, to its own.
            val d = deal()
            val from = if (d < 1f) dealFrom() else Offset.Zero
            translationX = dragOffset.x + from.x * (1f - d)
            translationY = dragOffset.y + from.y * (1f - d)
            val dealScale = 0.7f + 0.3f * d
            // Held: lifted toward the finger, a touch larger and turned, with a deeper shadow (see the tile below).
            scaleX = dealScale * (1f + 0.08f * lift)
            scaleY = dealScale * (1f + 0.08f * lift)
            rotationZ = -8f * (1f - d) + 2.5f * lift
            alpha = if (!motion && isDragged) DRAG_ALPHA else d.coerceIn(0f, 1f)
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(102.dp)
                .border(
                    width = if (isSelected || isCurrent) 2.dp else 0.dp,
                    color = if (isSelected) OsTheme.colors.accent else OsTheme.colors.ink.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(6.dp),
                )
                .padding(if (isSelected || isCurrent) 3.dp else 0.dp)
                .then(if (coverKey != null) Modifier.osSharedElement(SharedKeys.cover(coverKey)) else Modifier)
                .shadow((6f + 18f * lift).dp, shape)
                .clip(shape)
                .background(androidx.compose.ui.graphics.Color.White)
                .pointerInput(page.id, selectionMode, isCurrent) {
                    detectTapGestures(onTap = { if (selectionMode) onToggle() else onOpen() })
                }
                .onGloballyPositioned { thumbCoordinates = it }
                .onSizeChanged { thumbSize = it }
                // Routed by press (see routePage): a touch long press reorders, a mouse drag reorders inside the grid and drags the
                // page out beyond it or with Ctrl held, and a touch drag without a long press is left to the grid to scroll.
                .pointerInput(page.id, dragLabel) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        followPress(
                            down = down,
                            touchSlop = viewConfiguration.touchSlop,
                            longPressMillis = viewConfiguration.longPressTimeoutMillis,
                            insideOf = { offset ->
                                val rect = gridRect()
                                val coordinates = thumbCoordinates
                                if (rect == null || coordinates == null) true else rect.contains(coordinates.localToRoot(offset))
                            },
                            decide = { press ->
                                when (routePage(press.pointer, press.gesture, press.outside, press.ctrl)) {
                                    PageRoute.REORDER -> {
                                        onDragStart()
                                        true
                                    }
                                    PageRoute.DRAG_OUT -> {
                                        pageUri()?.let { startDragOut(view, listOf(it), DRAG_OUT_PAGE_MIME, dragLabel, thumbSize.width, thumbSize.height, paper) }
                                        false
                                    }
                                    PageRoute.NONE -> false
                                }
                            },
                            onMove = { press, change ->
                                when (routePage(press.pointer, press.gesture, press.outside, press.ctrl)) {
                                    PageRoute.REORDER -> {
                                        onDrag(change.positionChange())
                                        true
                                    }
                                    // A mouse drag that left the grid turns into a drag out: the reorder is cancelled first.
                                    PageRoute.DRAG_OUT -> {
                                        pageUri()?.let { startDragOut(view, listOf(it), DRAG_OUT_PAGE_MIME, dragLabel, thumbSize.width, thumbSize.height, paper) }
                                        false
                                    }
                                    PageRoute.NONE -> false
                                }
                            },
                            onEnd = { cancelled -> onDragEnd(cancelled) },
                        )
                    }
                }
                .semantics {
                    contentDescription = pageDescription
                    selected = isSelected
                    role = Role.Button
                    customActions = buildList {
                        add(
                            CustomAccessibilityAction(rotateLabel) {
                                onRotate()
                                true
                            },
                        )
                        if (position > 0) {
                            add(
                                CustomAccessibilityAction(earlierLabel) {
                                    onMove(-1)
                                    true
                                },
                            )
                        }
                        if (position < total - 1) {
                            add(
                                CustomAccessibilityAction(laterLabel) {
                                    onMove(1)
                                    true
                                },
                            )
                        }
                    }
                },
        ) {
            PageThumbnail(
                path = page.thumbPath,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                // The whole page, not a crop of it: a page turned on its side cropped into this upright tile looked unturned.
                contentScale = ContentScale.Fit,
                alignment = Alignment.TopCenter,
            )
            if (retake) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(22.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(OsTheme.colors.warning),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = OsIcons.Warning,
                        contentDescription = null,
                        tint = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        Text(
            text = (position + 1).toString(),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp).tabular(),
        )
    }
}

/** How far page [index] has dealt out when the whole deal is at [progress]: the cover first, the rest a beat apart. */
private fun dealFraction(progress: Float, index: Int): Float {
    if (index == 0) return 1f
    val total = DEAL_MILLIS + DEAL_STAGGER_MILLIS * DEAL_MAX_STEPS
    val start = DEAL_STAGGER_MILLIS * minOf(index, DEAL_MAX_STEPS).toFloat() / total
    val span = DEAL_MILLIS.toFloat() / total
    val t = ((progress - start) / span).coerceIn(0f, 1f)
    return 1f - (1f - t) * (1f - t) * (1f - t)
}

/** The distance from grid item [from] to item [to] as they are laid out now; zero when either is off screen. */
private fun slotDelta(state: LazyGridState, from: Int, to: Int): Offset {
    val items = state.layoutInfo.visibleItemsInfo
    val a = items.firstOrNull { it.index == from } ?: return Offset.Zero
    val b = items.firstOrNull { it.index == to } ?: return Offset.Zero
    return Offset((b.offset.x - a.offset.x).toFloat(), (b.offset.y - a.offset.y).toFloat())
}

/** The grid item a page held at item [from] and moved by [offset] would land on, as [PageReorder.target] decides. */
private fun dropIndex(state: LazyGridState, from: Int, offset: Offset, pages: Int): Int {
    val info = state.layoutInfo.visibleItemsInfo
    val self = info.firstOrNull { it.index == from } ?: return from
    val cells = info
        .filter { it.index in 1..pages }
        .map {
            PageReorder.Cell(
                it.index,
                it.offset.x.toFloat(),
                it.offset.y.toFloat(),
                (it.offset.x + it.size.width).toFloat(),
                (it.offset.y + it.size.height).toFloat(),
            )
        }
    return PageReorder.target(
        cells,
        self.offset.x + self.size.width / 2f + offset.x,
        self.offset.y + self.size.height / 2f + offset.y,
        from,
    )
}

/** One page's deal from the cover, the beat between two pages, and how many beats before the rest come together. */
private const val DEAL_MILLIS = 420
private const val DEAL_STAGGER_MILLIS = 55
private const val DEAL_MAX_STEPS = 8

/** The board's dashed "Add" tile at the end of the pages: more pages from the camera. */
@Composable
private fun AddPageCell(onClick: () -> Unit) {
    val label = stringResource(R.string.os_feature_document_impl_add)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(102.dp)
                .clip(RoundedCornerShape(4.dp))
                .drawBehind {
                    drawRoundRect(
                        color = androidx.compose.ui.graphics.Color.Gray.copy(alpha = 0.6f),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(
                            width = 1.5.dp.toPx(),
                            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                                floatArrayOf(5.dp.toPx(), 4.dp.toPx()),
                            ),
                        ),
                    )
                }
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                OsIcons.Add,
                contentDescription = null,
                tint = OsTheme.colors.inkFaint,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = label,
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
        )
    }
}

/**
 * The board's text card: "Text on page N", Copy all, and the page's recognised text. Tapping the text opens the page
 * viewer, where words can be selected and corrected (M1 1.8-09).
 */
@Composable
private fun PageTextCard(pageNumber: Int, text: String?, onCopy: () -> Unit, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .clip(shape)
            .background(OsTheme.colors.card)
            .border(1.dp, OsTheme.colors.outline, shape)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(start = 18.dp, end = 10.dp, top = 10.dp, bottom = 18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.os_feature_document_impl_text_on_page, pageNumber),
                color = OsTheme.colors.inkFaint,
                style = AppType.sectionHeader,
                modifier = Modifier.weight(1f),
            )
            Row(
                Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .clickable(role = Role.Button, onClick = onCopy)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    OsIcons.Copy,
                    contentDescription = null,
                    tint = OsTheme.colors.inkMuted,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.os_feature_document_impl_copy_all),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp),
                )
            }
        }
        Text(
            text = when {
                text == null -> stringResource(R.string.os_feature_document_impl_text_reading)
                text.isBlank() -> stringResource(R.string.os_feature_document_impl_text_none)
                else -> text.trim()
            },
            color = if (text.isNullOrBlank()) OsTheme.colors.inkFaint else OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = TEXT_PREVIEW_LINES,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp, end = 8.dp),
        )
    }
}

/**
 * The board's floating action dock: a glass bar with the saffron Share pill and three line-icon tools. It floats over the
 * pages, so it is one of the screen's glass surfaces.
 */
@Composable
private fun DocumentActionDock(
    glass: GlassState,
    onShare: () -> Unit,
    onEdit: () -> Unit,
    onCopyText: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassSurface(state = glass, modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_document_impl_action_share),
                onClick = onShare,
                icon = OsIcons.Share,
            )
            DockTool(
                OsIcons.Crop,
                stringResource(R.string.os_feature_document_impl_action_edit),
                onEdit,
                Modifier.weight(1f),
            )
            DockTool(
                OsIcons.Text,
                stringResource(R.string.os_feature_document_impl_action_copy_text),
                onCopyText,
                Modifier.weight(1f),
            )
            DockTool(
                OsIcons.Delete,
                stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_delete),
                onDelete,
                Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun DockTool(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .height(52.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, contentDescription = null, tint = OsTheme.colors.inkMuted, modifier = Modifier.size(21.dp))
        Text(text = label, color = OsTheme.colors.inkMuted, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

private const val PAGE_COLUMNS = 4
private const val TEXT_PREVIEW_LINES = 8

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
    onInsertFile: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    onSplit: () -> Unit = {},
    /** What was read off the text, with its page (M1 2.3-02). */
    extracted: List<ExtractedField> = emptyList(),
    /** Shows the page a value was read from; the sheet is closed first. */
    onOpenPage: (Int) -> Unit = {},
    onColor: (DocumentColor?) -> Unit,
    onOpenNotes: () -> Unit = {},
    storage: StorageBreakdown? = null,
    customFields: List<CustomFieldDef> = emptyList(),
    customValues: Map<String, CustomFieldValue> = emptyMap(),
    onSaveField: (fieldId: String, value: String) -> Unit = { _, _ -> },
    onClearField: (fieldId: String) -> Unit = {},
    /** The proactive section: due dates, the text's actions, page checks, duplicates, related and linked documents (M6 6.3). */
    proactive: @Composable () -> Unit = {},
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsTheme.colors.surfaceRaised,
        contentColor = OsTheme.colors.ink,
    ) {
        // The sheet is taller than a phone once the storage, the custom fields and the proactive section are in it: without a
        // scroll, everything below the values read from the text was cut off and could not be reached.
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            DetailsContent(
                document = document,
                onRename = onRename,
                onFields = onFields,
                onMerge = onMerge,
                onInsertFile = onInsertFile,
                onDelete = onDelete,
                onSplit = onSplit,
                onColor = onColor,
                extracted = extracted,
                onOpenPage = onOpenPage,
                onOpenNotes = onOpenNotes,
                storage = storage,
                customFields = customFields,
                customValues = customValues,
                onSaveField = onSaveField,
                onClearField = onClearField,
                proactiveSection = proactive,
            )
        }
    }
}

/**
 * The details sheet's content, without the sheet around it, so the screenshot test can draw it (FR-LIB-002, FR-LIB-005).
 */
@Composable
internal fun DetailsContent(
    document: Document,
    onRename: () -> Unit,
    onFields: () -> Unit,
    onMerge: () -> Unit,
    onInsertFile: () -> Unit,
    onDelete: () -> Unit,
    onSplit: () -> Unit,
    onColor: (DocumentColor?) -> Unit,
    /** What was read off the text, with its page (M1 2.3-02). */
    extracted: List<ExtractedField> = emptyList(),
    /** Shows the page a value was read from; the sheet is closed first. */
    onOpenPage: (Int) -> Unit = {},
    /** Opens the notes, voice notes and linked documents of this document (M2 6.6, FR-LIB-014). */
    onOpenNotes: () -> Unit = {},
    /** The document's files by kind, or null while they are being read (M2 6.6, FR-LIB-013). */
    storage: StorageBreakdown? = null,
    /** The custom fields of this document's type, and the values it holds for them (M6 6.1-05). */
    customFields: List<CustomFieldDef> = emptyList(),
    customValues: Map<String, CustomFieldValue> = emptyMap(),
    onSaveField: (fieldId: String, value: String) -> Unit = { _, _ -> },
    onClearField: (fieldId: String) -> Unit = {},
    /** The proactive section, placed after the values read from the text (M6 6.3). Empty when a screenshot draws the bare content. */
    proactiveSection: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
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
                icon = OsIcons.Edit,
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
        ColorLabelRow(color = document.color, onColor = onColor)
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
        ExtractedRows(fields = extracted, onOpenPage = onOpenPage)
        // What this document takes on disk, by kind (M2 6.6, FR-LIB-013), once the sheet has read it.
        storage?.let { breakdown ->
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_storage_pages),
                value = android.text.format.Formatter.formatShortFileSize(context, breakdown.originalBytes),
            )
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_storage_renders),
                value = android.text.format.Formatter.formatShortFileSize(context, breakdown.cacheBytes),
            )
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_storage_text),
                value = android.text.format.Formatter.formatShortFileSize(context, breakdown.textBytes),
            )
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_storage_history),
                value = android.text.format.Formatter.formatShortFileSize(context, breakdown.versionBytes),
            )
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_storage_voice),
                value = android.text.format.Formatter.formatShortFileSize(context, breakdown.audioBytes),
            )
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_storage_total),
                value = android.text.format.Formatter.formatShortFileSize(context, breakdown.totalBytes),
            )
        }
        OsTextButton(
            text = stringResource(R.string.os_feature_document_impl_action_notes),
            onClick = onOpenNotes,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        CustomFieldsSection(
            fields = customFields,
            values = customValues,
            onSave = onSaveField,
            onClear = onClearField,
        )
        proactiveSection()
        OsTextButton(
            text = stringResource(R.string.os_feature_document_impl_action_insert_file),
            onClick = onInsertFile,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        if (document.pageCount > 2) {
            OsTextButton(
                text = stringResource(R.string.os_feature_document_impl_split_at_separators),
                onClick = onSplit,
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

/**
 * The document's colour label (FR-LIB-002): the five colours and "No colour" as chips, the chosen one marked. A pick applies at once
 * and the notice that follows carries its one undo. Choosing the colour a document already has clears it, as a toggle does.
 */
@Composable
private fun ColorLabelRow(color: DocumentColor?, onColor: (DocumentColor?) -> Unit) {
    Column(
        Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.os_feature_document_impl_details_colour),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.labelLarge,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DocumentColor.entries.forEach { option ->
                OsChip(
                    text = stringResource(option.labelRes()),
                    selected = color == option,
                    onClick = { onColor(if (color == option) null else option) },
                )
            }
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_color_none),
                selected = color == null,
                onClick = { onColor(null) },
            )
        }
    }
}

/** A colour label's name, as the details sheet shows it. */
@StringRes
private fun DocumentColor.labelRes(): Int = when (this) {
    DocumentColor.SAFFRON -> R.string.os_feature_document_impl_color_saffron
    DocumentColor.CLAY -> R.string.os_feature_document_impl_color_clay
    DocumentColor.SAGE -> R.string.os_feature_document_impl_color_sage
    DocumentColor.SLATE -> R.string.os_feature_document_impl_color_slate
    DocumentColor.PLUM -> R.string.os_feature_document_impl_color_plum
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
        MoveTargets(merge, targets, onPick)
    }
}

/** What the move sheet holds, apart from the sheet itself, so it can be drawn on its own (a screenshot). */
@Composable
internal fun MoveTargets(merge: Boolean, targets: List<Document>, onPick: (DocumentId?) -> Unit) {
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
                // The row's 16 dp inset and these 4 line it up with the title at 20.
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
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
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                onClick = { onPick(target.id) },
            )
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

    MoveNotice.Kind.CUT_AT_SEPARATORS -> {
        plural(resources, R.plurals.os_feature_document_impl_notice_cut, notice.pages)
    }

    MoveNotice.Kind.NO_SEPARATORS -> {
        resources.getString(R.string.os_feature_document_impl_no_separators)
    }

    MoveNotice.Kind.CUT_FAILED -> {
        resources.getString(R.string.os_feature_document_impl_cut_failed)
    }

    MoveNotice.Kind.COLORED -> {
        resources.getString(R.string.os_feature_document_impl_notice_colored)
    }

    MoveNotice.Kind.FIELD_SAVED -> resources.getString(R.string.os_feature_document_impl_notice_field_saved)
    MoveNotice.Kind.FIELD_CLEARED -> resources.getString(R.string.os_feature_document_impl_notice_field_cleared)
    MoveNotice.Kind.FIELD_REFUSED -> resources.getString(R.string.os_feature_document_impl_notice_field_refused)
}

/** How many shots of one print can be combined: two to four (M1 1.20-01). */
private val GLARE_SHOTS = 2..4

/**
 * The date, issuer and title read from the text (M1 2.3-02, FR-AI-004). Each row says where the value was read, with how sure the
 * reader was; a tap shows that page, so the person can check the value against the scan.
 */
@Composable
internal fun ExtractedRows(fields: List<ExtractedField>, onOpenPage: (Int) -> Unit) {
    OsSectionHeader(
        text = stringResource(R.string.os_feature_document_impl_extracted_title),
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
    if (fields.isEmpty()) {
        Text(
            text = stringResource(R.string.os_feature_document_impl_extracted_empty),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
    }
    fields.forEach { field ->
        val label = stringResource(
            when (field.field) {
                MetadataField.DATE -> R.string.os_feature_document_impl_extracted_date
                MetadataField.ISSUER -> R.string.os_feature_document_impl_extracted_issuer
                MetadataField.TITLE -> R.string.os_feature_document_impl_extracted_title_field
            },
        )
        val value = when (field.field) {
            MetadataField.DATE -> LocalDate.parse(field.value)
                .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
            else -> field.value
        }
        OsListRow(
            title = value,
            subtitle = stringResource(
                R.string.os_feature_document_impl_extracted_row,
                label,
                field.pageIndex + 1,
                (field.confidence * 100f).roundToInt(),
            ),
            onClick = { onOpenPage(field.pageIndex) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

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
    val scope = rememberCoroutineScope()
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
            // The card as a vCard file, shared from the share sheet (FR-SND-017). The file is written off the main thread.
            onShare = { draft -> scope.launch { context.startActivity(ShareFiles.vCard(context, draft)) } },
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
