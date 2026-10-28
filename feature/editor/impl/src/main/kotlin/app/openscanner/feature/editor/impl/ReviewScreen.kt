// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize as PagerPageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.onboarding.FirstSaveSettings
import app.openscanner.core.designsystem.component.FirstSaveNote
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsMenuButton
import app.openscanner.core.designsystem.component.OsMenuDivider
import app.openscanner.core.designsystem.component.OsMenuItem
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.motion.osSharedElement
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.document.UndoToken
import app.openscanner.core.domain.filter.AdjustmentLimits
import app.openscanner.core.domain.filter.FilterSpec
import app.openscanner.core.domain.ops.BlurMode
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.crop.CropEditorSurface
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.feature.editor.api.reviewPageSharedKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min

/**
 * The review screen (FR-CAP-004, FR-EDT-001..008), as the darkroom artboard draws it (R.11, R2).
 *
 * The pages are a **stack** you swipe through: the page in front fills the screen, the pages already looked at lean aside with
 * a tick, and the next waits on the right. A filter is one tap on one of five chips and the picture develops in place. Adjust
 * holds the sliders, the paper and the clean-up tools. Past the last page the stack gives way to the summary: the name, the
 * folder, Add a page, and the one finishing action, "Save 3 pages". Crop, erase and blur still take the whole screen while they
 * run, as before.
 *
 * Every change is a change to the page's recipe, so every change can be undone from the snackbar (FR-UX-005).
 */
@Composable
fun ReviewScreen(
    documentId: DocumentId,
    startPageId: PageId?,
    /** The filters the app offers, so this module needs no registry of its own. */
    filters: List<FilterSpec>,
    onDone: () -> Unit,
    onAddPages: () -> Unit,
    onRetake: (PageId) -> Unit,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    /** Opens the share sheet for the saved document. The snackbar after a save offers it (FR-UX-003); null hides the offer. */
    onShare: (() -> Unit)? = null,
    /**
     * The privacy promise that waits for the first saved page (R.10, `FirstSaveSettings.promiseDue`). When it is due, a save keeps
     * the person on the summary with the one-time note until they choose Keep it or Scan another page, and either clears it.
     * Null (tests, previews) never shows the note.
     */
    firstSave: TypedSettingsStore<FirstSaveSettings>? = null,
    /** Opens the camera for another page, from the first-save note's "Scan another page" (R.10). */
    onScanAnother: () -> Unit = {},
) {
    val viewModel = osAssistedViewModel<ReviewViewModel>(
        key = "review-${documentId.value}",
        extras = reviewExtras(documentId, startPageId),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val undoHost = LocalUndoHost.current
    val scope = rememberCoroutineScope()
    var adjustOpen by remember { mutableStateOf(false) }
    // The one-time first-save note: due after a save when the promise is kept, and shown until the person chooses (R.10).
    var firstSaveDue by remember { mutableStateOf(false) }
    // The promise as the store says now, watched from the moment the Review opens, so the save does not depend on one read made
    // as the screen is leaving. The save still asks the store once more (below): a promise set while the Review was open counts.
    val promiseFlow = remember(firstSave) { firstSave?.flow ?: flowOf(FirstSaveSettings.Default) }
    val promise by promiseFlow.collectAsStateWithLifecycle(initialValue = FirstSaveSettings.Default)

    // The appearance is committed and re-rendered only once the user stops changing it. A slider drag emits a value per frame, and
    // rendering each one would mean a full encode per frame of a gesture.
    LaunchedEffect(state.filter, state.adjustments) {
        delay(APPEARANCE_SETTLE_MS)
        if (!state.isCropping) viewModel.onAction(ReviewAction.Render)
    }

    // Every operation hands back its own undo, and the snackbar is where the person finds it (FR-UX-005).
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    val undoMessage = state.undo?.let { token -> undoMessage(token.operation) }
    LaunchedEffect(state.undo) {
        val token = state.undo ?: return@LaunchedEffect
        // The snackbar owns the token from here: it carries it back in the Undo action, a second operation replaces it, and one
        // that is ignored simply stops being offered.
        undoHost?.showUndo(undoMessage.orEmpty(), undoLabel) { viewModel.onAction(ReviewAction.Undo(token)) }
        viewModel.onAction(ReviewAction.DismissUndo)
    }

    // Leaving commits what has not been yet: a crop still being dragged, a look tapped less than the settle time ago, the name.
    val leave: () -> Unit = { viewModel.commitAndExit(onBack) }
    // Back first leaves the tool in hand (crop, erase, blur) and returns to the page; only from the page does it leave the Review.
    // Back in Crop used to leave the whole Review (critique 2026-10-26).
    val back: () -> Unit = {
        when {
            state.isCropping -> viewModel.onAction(ReviewAction.CancelCrop)
            state.isErasing -> viewModel.onAction(ReviewAction.CancelErase)
            state.isBlurring -> viewModel.onAction(ReviewAction.CancelBlur)
            else -> leave()
        }
    }
    BackHandler(onBack = back)

    // Adding a page hands the screen to the camera, and the name typed on the summary is not kept by anything else: it is
    // written first, as leaving is.
    val addPages: () -> Unit = { viewModel.commitAndExit(onAddPages) }

    // Saves the pages and leaves. The snackbar then offers Share for the saved document, which the person may take or let go.
    // When the first-save promise is due, the person stays on the summary with the note instead, and leaves by its choice.
    val share = onShare
    val savedMessage = pluralStringResource(R.plurals.os_feature_editor_impl_saved_pages, state.pageCount, state.pageCount)
    val shareLabel = stringResource(R.string.os_feature_editor_impl_share)
    val save: () -> Unit = {
        viewModel.commitAndExit {
            scope.launch {
                // The pages are written by now (the callback runs after the commit), and the screen leaves only after this
                // answer, so neither the save nor the exit can overtake the read.
                val store = firstSave
                val due = store != null && (promise.promiseDue || store.get().promiseDue)
                // One confirmation: the first save's note, or the "Saved" snackbar with Share, never both stacked (critique 2026-10-26).
                if (due) {
                    firstSaveDue = true
                } else {
                    if (share != null) undoHost?.offerUndo(message = savedMessage, undoLabel = shareLabel, onUndo = { share() })
                    onDone()
                }
            }
        }
    }
    // The note's two choices both clear the promise first, so it is never shown twice; then the screen goes where the choice says.
    val chooseFirstSave: (() -> Unit) -> Unit = { then ->
        firstSaveDue = false
        scope.launch {
            firstSave?.update { it.copy(promiseDue = false) }
            then()
        }
    }

    Column(modifier.fillMaxSize().statusBarsPadding()) {
        ReviewHeader(
            title = stringResource(
                if (state.isCropping) {
                    R.string.os_feature_editor_impl_crop_title
                } else if (state.isErasing) {
                    R.string.os_feature_editor_impl_erase_title
                } else if (state.isBlurring) {
                    R.string.os_feature_editor_impl_blur_title
                } else {
                    R.string.os_feature_editor_impl_review_title
                },
            ),
            // Where the person is in the stack, as dots (TalkBack still hears "Page 2 of 3"); none on the summary or a brush.
            subtitle = {
                if (state.hasPages && !state.isBrushing && !state.isCropping && !state.summaryOpen) {
                    PageDots(
                        current = state.currentIndex,
                        count = state.pageCount,
                        onSelect = { viewModel.onAction(ReviewAction.SelectPage(it)) },
                        onMove = { viewModel.onAction(ReviewAction.MoveCurrent(it - state.currentIndex)) },
                    )
                }
            },
            onBack = back,
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when {
                        state.isCropping -> OsTextButton(
                            text = stringResource(R.string.os_feature_editor_impl_done),
                            color = OsTheme.colors.ink,
                            onClick = { viewModel.onAction(ReviewAction.CommitCrop) },
                        )

                        state.isErasing -> OsTextButton(
                            text = stringResource(R.string.os_feature_editor_impl_done),
                            color = OsTheme.colors.ink,
                            enabled = state.eraserStrokes.isNotEmpty(),
                            onClick = { viewModel.onAction(ReviewAction.ApplyErase) },
                        )

                        state.isBlurring -> OsTextButton(
                            text = stringResource(R.string.os_feature_editor_impl_done),
                            color = OsTheme.colors.ink,
                            enabled = state.blurStrokes.isNotEmpty(),
                            onClick = { viewModel.onAction(ReviewAction.ApplyBlur) },
                        )

                        state.hasPages -> {
                            // Share saves the pages and opens the share at once: Done, Share, the app (FR-UX-003, PRD F1).
                            if (share != null) {
                                OsIconButton(
                                    icon = OsIcons.Share,
                                    contentDescription = shareLabel,
                                    onClick = { viewModel.commitAndExit { share() } },
                                )
                            }
                            if (!state.summaryOpen) {
                                PageMenu(
                                    state = state,
                                    titleFormat = stringResource(R.string.os_feature_editor_impl_trash_page_title),
                                    onAction = viewModel::onAction,
                                )
                            }
                        }

                        else -> Unit
                    }
                }
            },
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !state.hasPages -> {
                    if (!state.loading) {
                        Text(
                            text = stringResource(R.string.os_feature_editor_impl_empty),
                            color = OsTheme.colors.inkMuted,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }

                state.isCropping && state.originalPath != null -> {
                    CropEditorSurface(
                        imagePath = state.originalPath!!,
                        imageWidth = state.originalWidth,
                        imageHeight = state.originalHeight,
                        quad = state.quad,
                        detectedQuad = state.detectedQuad,
                        onQuadChange = { viewModel.onAction(ReviewAction.SetQuad(it)) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                state.isErasing -> {
                    EraserSurface(
                        imagePath = state.resultPath ?: state.originalPath,
                        imageWidth = state.resultWidth,
                        imageHeight = state.resultHeight,
                        strokes = state.eraserStrokes,
                        brushRadius = state.brushRadius,
                        onStroke = { viewModel.onAction(ReviewAction.AddStroke(it)) },
                        modifier = Modifier.fillMaxSize(),
                        wand = state.wand,
                        onWand = { (x, y) -> viewModel.onAction(ReviewAction.Wand(x, y)) },
                    )
                }

                state.isBlurring -> {
                    EraserSurface(
                        imagePath = state.resultPath ?: state.originalPath,
                        imageWidth = state.resultWidth,
                        imageHeight = state.resultHeight,
                        strokes = state.blurStrokes,
                        brushRadius = state.brushRadius,
                        onStroke = { viewModel.onAction(ReviewAction.AddBlurStroke(it)) },
                        modifier = Modifier.fillMaxSize(),
                        shade = OsTheme.colors.accent.copy(alpha = BLUR_SHADE_ALPHA),
                    )
                }

                else -> {
                    ReviewStack(
                        state = state,
                        onAction = viewModel::onAction,
                        onAddPages = addPages,
                        onSave = save,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            if (state.rendering && !state.summaryOpen) {
                // A thin bar along the page's foot rather than a spinner over the text.
                LinearProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 64.dp, vertical = 6.dp)
                        .fillMaxWidth()
                        .height(2.dp)
                        .clip(RoundedCornerShape(1.dp)),
                    color = OsTheme.colors.ink,
                    trackColor = OsTheme.colors.outline,
                    gapSize = 0.dp,
                )
            }
            if (state.retakeSuggested && !state.isCropping && !state.isBrushing && !state.summaryOpen) {
                RetakeNotice(
                    grade = state.quality?.grade?.name.orEmpty(),
                    onRetake = { state.currentPage?.let { onRetake(it.id) } },
                    onDismiss = { viewModel.onAction(ReviewAction.DismissRetake) },
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                )
            }
        }

        if (firstSaveDue) {
            FirstSaveNote(
                message = stringResource(R.string.os_feature_editor_impl_first_save_message),
                keepLabel = stringResource(R.string.os_feature_editor_impl_first_save_keep),
                scanAnotherLabel = stringResource(R.string.os_feature_editor_impl_first_save_scan_another),
                onKeep = { chooseFirstSave(onDone) },
                onScanAnother = { chooseFirstSave(onScanAnother) },
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        when {
            state.isCropping -> CropToolbar(state = state, onAction = viewModel::onAction)
            state.isErasing -> EraserToolbar(state = state, onAction = viewModel::onAction)
            state.isBlurring -> BlurToolbar(state = state, onAction = viewModel::onAction)
            state.hasPages && !state.summaryOpen -> {
                // The chips and the bar take the few values they show, not the whole state: the state changes on every live
                // preview tick during a slider drag, and these would otherwise redraw on each one.
                FilterChips(
                    selectedFilterId = state.filter.id,
                    autoChoice = state.autoChoice,
                    onFilter = { id ->
                        // Choosing a look applies the adjustments it implies, so Whiteboard gets the shadow pass it is for.
                        viewModel.onAction(ReviewAction.SetFilter(id))
                        val implied = filters.firstOrNull { it.id == id }?.impliedAdjustments
                        if (implied != null && !implied.isDefault) {
                            viewModel.onAction(ReviewAction.SetAdjustments(AdjustmentLimits.clamp(implied)))
                        }
                    },
                )
                ReviewBar(
                    messageKey = state.messageKey,
                    currentPageId = state.currentPage?.id,
                    onAction = viewModel::onAction,
                    onRetake = onRetake,
                    onAdjust = { adjustOpen = true },
                )
            }

            else -> Unit
        }

        if (adjustOpen && state.hasPages && !state.isBrushing && !state.isCropping) {
            AdjustSheet(
                state = state,
                onAction = viewModel::onAction,
                onErase = {
                    adjustOpen = false
                    viewModel.onAction(ReviewAction.EnterErase)
                },
                onBlur = {
                    adjustOpen = false
                    viewModel.onAction(ReviewAction.EnterBlur)
                },
                onDismiss = { adjustOpen = false },
            )
        }
        if (state.folderSheetOpen) {
            FolderSheet(
                folders = state.folders,
                current = state.folder?.id,
                onPick = { viewModel.onAction(ReviewAction.SetFolder(it)) },
                onDismiss = { viewModel.onAction(ReviewAction.ShowFolderSheet(false)) },
            )
        }
    }
}

/**
 * The stack of pages (R.11, R2): the page in front fills the screen, the pages already looked at lean aside with a tick, and the
 * next waits on the right. Past the last page the summary sits at the end.
 *
 * The stack and the view model follow each other. A swipe that settles on a page shows that page; the view model moving on (a
 * delete, a move, an undo) moves the stack to match. While one page is zoomed, the stack does not swipe, so a pinch and a pan stay
 * on the page (gesture priority: zoomed means pan, not turn).
 */
@Composable
private fun ReviewStack(
    state: ReviewUiState,
    onAction: (ReviewAction) -> Unit,
    onAddPages: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier) {
        val pageWidth = maxWidth - STACK_INSET * 2
        val pagerState = rememberPagerState(initialPage = state.currentIndex) { state.pageCount + 1 }
        var zoomed by remember { mutableStateOf(false) }
        val latest by rememberUpdatedState(state)

        // The view model follows the stack: a settled swipe is a page, or the summary past the last one.
        LaunchedEffect(pagerState.settledPage) {
            val page = pagerState.settledPage
            val current = latest
            when {
                page >= current.pageCount -> if (!current.summaryOpen) onAction(ReviewAction.ShowSummary)
                page != current.currentIndex || current.summaryOpen -> onAction(ReviewAction.SelectPage(page))
            }
        }
        // The stack follows the view model: a delete, a move or an undo moves the page in front.
        val target = if (state.summaryOpen) state.pageCount else state.currentIndex
        LaunchedEffect(target, state.pageCount) {
            if (pagerState.settledPage != target) pagerState.animateScrollToPage(target)
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            pageSize = PagerPageSize.Fixed(pageWidth),
            contentPadding = PaddingValues(horizontal = STACK_INSET),
            pageSpacing = STACK_SPACING,
            userScrollEnabled = !zoomed,
            beyondViewportPageCount = 1,
        ) { index ->
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        stackLook(index - (pagerState.currentPage + pagerState.currentPageOffsetFraction))
                    },
            ) {
                val page = state.pages.getOrNull(index)
                when {
                    index >= state.pageCount -> SummaryPage(
                        state = state,
                        onAction = onAction,
                        onAddPages = onAddPages,
                        onSave = onSave,
                        modifier = Modifier.fillMaxSize(),
                    )

                    page == null -> Unit

                    index == state.currentIndex && !state.summaryOpen -> ZoomablePage(
                        pageKey = page.id.value,
                        onZoomed = { zoomed = it },
                        modifier = Modifier
                            .fillMaxSize()
                            .osSharedElement(reviewPageSharedKey(page.id.value)),
                    ) {
                        ResultImage(
                            path = state.resultPath ?: state.originalPath,
                            filterKey = state.filter.id,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    else -> StackPicture(
                        page = page,
                        reviewed = index < state.currentIndex || state.summaryOpen,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

/**
 * How a page of the stack looks at [distance] pages from the one in front: a page already looked at shrinks and leans aside to the
 * left, the one waiting on the right turns a little, and the page in front is untouched.
 */
private fun GraphicsLayerScope.stackLook(distance: Float) {
    val away = abs(distance).coerceAtMost(1f)
    val scale = 1f - STACK_SHRINK * away
    scaleX = scale
    scaleY = scale
    rotationZ = (if (distance < 0f) -STACK_LEAN else STACK_LEAN) * away
    alpha = 1f - STACK_FADE * away
}

/** A page that is not in front: its thumbnail, with a tick once it has been looked at. */
@Composable
private fun StackPicture(page: Page, reviewed: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.padding(horizontal = 20.dp, vertical = 14.dp), contentAlignment = Alignment.Center) {
        PageThumbnail(
            path = page.thumbPath,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
            background = Color.Transparent,
        )
        if (reviewed) {
            Icon(
                OsIcons.Check,
                contentDescription = stringResource(R.string.os_feature_editor_impl_cd_reviewed),
                tint = OsTheme.colors.ink,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(28.dp)
                    .background(OsTheme.colors.paper, CircleShape)
                    .padding(5.dp),
            )
        }
    }
}

/**
 * One page in front: its picture, pinch-zoomable. Two fingers zoom it, and once zoomed a one-finger drag pans it; at normal size a
 * one-finger swipe is left to the stack, which turns the page. The page reports whether it is zoomed, so the stack holds still.
 */
@Composable
private fun ZoomablePage(
    pageKey: String,
    onZoomed: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var scale by remember(pageKey) { mutableFloatStateOf(1f) }
    var offset by remember(pageKey) { mutableStateOf(Offset.Zero) }
    var box by remember(pageKey) { mutableStateOf(IntSize.Zero) }
    DisposableEffect(pageKey) { onDispose { onZoomed(false) } }
    Box(
        modifier
            .onSizeChanged { box = it }
            .pointerInput(pageKey) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val multi = event.changes.count { it.pressed } > 1
                        if (multi || scale > 1f) {
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            scale = (scale * zoom).coerceIn(1f, MAX_SCALE)
                            val limitX = (box.width * (scale - 1f)) / 2f
                            val limitY = (box.height * (scale - 1f)) / 2f
                            offset = Offset(
                                (offset.x + pan.x).coerceIn(-limitX, limitX),
                                (offset.y + pan.y).coerceIn(-limitY, limitY),
                            )
                            onZoomed(scale > 1f)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
    ) {
        content()
    }
}

/**
 * The summary past the last page (R.11): the pages fanned out, the name (editable, saved with the pages), the folder, Add a page,
 * and the one finishing action, "Save 3 pages".
 */
@Composable
private fun SummaryPage(
    state: ReviewUiState,
    onAction: (ReviewAction) -> Unit,
    onAddPages: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SummaryFan(pages = state.pages)
        Spacer(Modifier.height(20.dp))
        OutlinedTextField(
            value = state.title,
            onValueChange = { onAction(ReviewAction.SetTitle(it)) },
            label = { Text(stringResource(R.string.os_feature_editor_impl_summary_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        FolderRow(
            folder = state.folder,
            onClick = { onAction(ReviewAction.ShowFolderSheet(true)) },
        )
        Spacer(Modifier.height(12.dp))
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_editor_impl_summary_add_page),
            icon = OsIcons.Add,
            modifier = Modifier.fillMaxWidth(),
            onClick = onAddPages,
        )
        Spacer(Modifier.height(24.dp))
        OsPrimaryButton(
            text = pluralStringResource(R.plurals.os_feature_editor_impl_save_pages, state.pageCount, state.pageCount),
            enabled = state.hasPages,
            modifier = Modifier.fillMaxWidth(),
            onClick = onSave,
        )
    }
}

/** The pages fanned out, up to three of them, as the board's summary draws them. */
@Composable
private fun SummaryFan(pages: List<Page>) {
    val shown = min(pages.size, FAN_MAX)
    Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
        pages.take(FAN_MAX).forEachIndexed { index, page ->
            val angle = (index - (shown - 1) / 2f) * FAN_ANGLE
            PageThumbnail(
                path = page.thumbPath,
                contentDescription = null,
                modifier = Modifier
                    .size(width = 96.dp, height = 128.dp)
                    .graphicsLayer { rotationZ = angle },
                contentScale = ContentScale.Fit,
                background = Color.Transparent,
            )
        }
    }
}

/** The folder the document sits in, as a row that opens the folder choice. */
@Composable
private fun FolderRow(folder: Folder?, onClick: () -> Unit) {
    val top = stringResource(R.string.os_feature_editor_impl_folder_top)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            OsIcons.Folder,
            contentDescription = null,
            tint = OsTheme.colors.inkMuted,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = folder?.name ?: top,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.os_feature_editor_impl_folder_label),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Icon(
            OsIcons.ChevronRight,
            contentDescription = null,
            tint = OsTheme.colors.inkFaint,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** The folder choice: the top of the library, or one folder. The chosen one is marked. */
@Composable
private fun FolderSheet(
    folders: List<Folder>,
    current: FolderId?,
    onPick: (FolderId?) -> Unit,
    onDismiss: () -> Unit,
) {
    OsBottomSheet(onDismiss = onDismiss, title = stringResource(R.string.os_feature_editor_impl_folder_title)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            FolderChoice(
                label = stringResource(R.string.os_feature_editor_impl_folder_top),
                selected = current == null,
                onClick = { onPick(null) },
            )
            folders.forEach { folder ->
                FolderChoice(
                    label = folder.name,
                    selected = folder.id == current,
                    onClick = { onPick(folder.id) },
                )
            }
        }
    }
}

@Composable
private fun FolderChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = if (selected) OsTheme.colors.ink else OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                OsIcons.Check,
                contentDescription = stringResource(R.string.os_feature_editor_impl_cd_chosen),
                tint = OsTheme.colors.ink,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * The stack's dots (R.11): where the person is among the pages. A tap goes to a page; a long press and a drag moves the page in
 * front to where the finger lets go, as the stack's own order (D2). TalkBack reads "Page 2 of 3".
 */
@Composable
private fun PageDots(
    current: Int,
    count: Int,
    onSelect: (Int) -> Unit,
    onMove: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.os_feature_editor_impl_page_of, current + 1, count)
    var dragTo by remember { mutableIntStateOf(-1) }
    val ink = OsTheme.colors.ink
    val faint = OsTheme.colors.inkFaint
    Canvas(
        modifier
            .fillMaxWidth()
            .height(20.dp)
            .semantics { contentDescription = label }
            .pointerInput(count) {
                detectTapGestures(onTap = { at -> dotAt(at.x, size.width.toFloat(), count)?.let(onSelect) })
            }
            .pointerInput(count, current) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { at -> dragTo = dotAt(at.x, size.width.toFloat(), count) ?: -1 },
                    onDrag = { change, _ ->
                        change.consume()
                        dotAt(change.position.x, size.width.toFloat(), count)?.let { dragTo = it }
                    },
                    onDragEnd = {
                        if (dragTo in 0 until count && dragTo != current) onMove(dragTo)
                        dragTo = -1
                    },
                    onDragCancel = { dragTo = -1 },
                )
            },
    ) {
        if (count <= 0) return@Canvas
        val slot = size.width / count
        val radius = min(DOT_RADIUS.toPx(), slot / 3f)
        val shown = if (dragTo >= 0) dragTo else current
        for (index in 0 until count) {
            val front = index == shown
            drawCircle(
                color = if (front) ink else faint,
                radius = if (front) radius * FRONT_DOT_SCALE else radius,
                center = Offset(slot * (index + 0.5f), size.height / 2f),
            )
        }
    }
}

/** The dot under a horizontal position, when there are [count] dots across [width]. */
private fun dotAt(x: Float, width: Float, count: Int): Int? {
    if (count <= 0 || width <= 0f) return null
    return (x / width * count).toInt().coerceIn(0, count - 1)
}

/** The page's menu: move it earlier or later, or send it to Trash (R.2: Undo puts it back). */
@Composable
private fun PageMenu(state: ReviewUiState, titleFormat: String, onAction: (ReviewAction) -> Unit) {
    OsMenuButton {
        OsMenuItem(
            label = stringResource(R.string.os_feature_editor_impl_cd_move_left),
            icon = OsIcons.NudgeLeft,
            enabled = state.currentIndex > 0,
            onClick = { onAction(ReviewAction.MoveCurrent(-1)) },
        )
        OsMenuItem(
            label = stringResource(R.string.os_feature_editor_impl_cd_move_right),
            icon = OsIcons.NudgeRight,
            enabled = state.currentIndex < state.pageCount - 1,
            onClick = { onAction(ReviewAction.MoveCurrent(1)) },
        )
        OsMenuDivider()
        OsMenuItem(
            label = stringResource(R.string.os_feature_editor_impl_cd_delete),
            icon = OsIcons.Delete,
            danger = true,
            enabled = state.currentPage != null,
            onClick = { onAction(ReviewAction.DeleteCurrent(titleFormat)) },
        )
    }
}

/** The one-tap filters under the page: Auto, Original, Colour, Gray and B&W (R.11). */
@Composable
private fun FilterChips(selectedFilterId: String, autoChoice: String?, onFilter: (String) -> Unit) {
    // Five chips with "Auto (Colour)" among them do not fit 360 dp, and at a large font nothing would. The row scrolls, and the
    // edge the rest of the row is behind fades, so a cut chip reads as "more this way" rather than as a clipped label; the
    // padding is inside the scroll, so the last chip comes clear of the edge (R.fixA1).
    val scroll = rememberScrollState()
    Row(
        Modifier
            .fillMaxWidth()
            .chipEdgeFade(scroll)
            .horizontalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FILTER_CHOICES.forEach { id ->
            OsChip(
                text = filterLabel(id, autoChoice),
                selected = selectedFilterId == id,
                onClick = { onFilter(id) },
            )
        }
    }
}

/**
 * Fades the edge of a scrolling row that has more behind it: the end while there is more to scroll to, the start once it has
 * scrolled. The fade is a mask over what the row drew (no colour of its own), so it works on any background, and it follows the
 * layout direction, so in a right-to-left language the start is on the right.
 */
private fun Modifier.chipEdgeFade(scroll: ScrollState): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val edge = CHIP_FADE.toPx().coerceAtMost(size.width / 2f)
        val rtl = layoutDirection == LayoutDirection.Rtl
        // Seen from the left edge: in a left-to-right row that is the start, in a right-to-left one the end.
        val moreLeft = if (rtl) scroll.canScrollForward else scroll.canScrollBackward
        val moreRight = if (rtl) scroll.canScrollBackward else scroll.canScrollForward
        if (moreLeft) {
            drawRect(
                brush = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = edge),
                topLeft = Offset.Zero,
                size = Size(edge, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
        if (moreRight) {
            drawRect(
                brush = Brush.horizontalGradient(
                    listOf(Color.Black, Color.Transparent),
                    startX = size.width - edge,
                    endX = size.width,
                ),
                topLeft = Offset(size.width - edge, 0f),
                size = Size(edge, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/** The header: back, the title, the dots (or a crop's or brush's action), and the page's menu. */
@Composable
private fun ReviewHeader(
    title: String,
    subtitle: @Composable () -> Unit,
    onBack: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 10.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsIconButton(
            icon = OsIcons.Back,
            contentDescription = stringResource(R.string.os_feature_editor_impl_cd_back),
            onClick = onBack,
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            subtitle()
        }
        trailing()
    }
}

/**
 * "Retake suggested" (M1 1.21-01): a chip over the top of the picture when the page's text was read badly, with the grade, a tap
 * to retake the page, and a small close that stops it being shown again for this page (FR-CAP-008). It never blocks saving.
 */
@Composable
private fun RetakeNotice(grade: String, onRetake: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_retake_suggested, grade),
            selected = true,
            onClick = onRetake,
        )
        OsIconButton(
            icon = OsIcons.Close,
            contentDescription = stringResource(R.string.os_feature_editor_impl_retake_dismiss),
            onClick = onDismiss,
            size = 40.dp,
        )
    }
}

/** The eraser's controls: how big the brush is, take back the last stroke, clear them all, or leave (M1 1.19-02). */
@Composable
private fun EraserToolbar(state: ReviewUiState, onAction: (ReviewAction) -> Unit) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(
                if (state.wand) {
                    R.string.os_feature_editor_impl_wand_hint
                } else {
                    R.string.os_feature_editor_impl_erase_hint
                },
            ),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        BrushMessage(state.messageKey)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_brush_small),
                selected = !state.wand && state.brushRadius == BRUSH_SMALL,
                onClick = { brush(onAction, BRUSH_SMALL) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_brush_medium),
                selected = !state.wand && state.brushRadius == BRUSH_MEDIUM,
                onClick = { brush(onAction, BRUSH_MEDIUM) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_brush_large),
                selected = !state.wand && state.brushRadius == BRUSH_LARGE,
                onClick = { brush(onAction, BRUSH_LARGE) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_wand),
                selected = state.wand,
                onClick = { onAction(ReviewAction.SetWand(true)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_erase_undo_stroke),
                enabled = state.eraserStrokes.isNotEmpty(),
                onClick = { onAction(ReviewAction.UndoStroke) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_erase_clear),
                enabled = state.eraserStrokes.isNotEmpty(),
                onClick = { onAction(ReviewAction.ClearStrokes) },
            )
            OsChip(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_cancel),
                onClick = { onAction(ReviewAction.CancelErase) },
            )
        }
    }
}

private fun brush(onAction: (ReviewAction) -> Unit, radius: Int) {
    onAction(ReviewAction.SetWand(false))
    onAction(ReviewAction.SetBrushRadius(radius))
}

/**
 * The blur brush's controls (FR-EDT-018): pixelate or blur, how strong, how big the brush is, take back the last stroke, clear
 * them, or leave. The mode and the strength belong to the whole blur on the page, so they apply to every stroke it holds.
 */
@Composable
private fun BlurToolbar(state: ReviewUiState, onAction: (ReviewAction) -> Unit) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.os_feature_editor_impl_blur_hint),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        BrushMessage(state.messageKey)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_blur_pixelate),
                selected = state.blurMode == BlurMode.PIXELATE,
                onClick = { onAction(ReviewAction.SetBlurMode(BlurMode.PIXELATE)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_blur_soften),
                selected = state.blurMode == BlurMode.BLUR,
                onClick = { onAction(ReviewAction.SetBlurMode(BlurMode.BLUR)) },
            )
            Text(
                text = stringResource(R.string.os_feature_editor_impl_blur_strength),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.labelMedium,
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_blur_light),
                selected = state.blurStrength == BLUR_LIGHT,
                onClick = { onAction(ReviewAction.SetBlurStrength(BLUR_LIGHT)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_blur_medium),
                selected = state.blurStrength == BLUR_MEDIUM,
                onClick = { onAction(ReviewAction.SetBlurStrength(BLUR_MEDIUM)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_blur_strong),
                selected = state.blurStrength == BLUR_STRONG,
                onClick = { onAction(ReviewAction.SetBlurStrength(BLUR_STRONG)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_brush_small),
                selected = state.brushRadius == BRUSH_SMALL,
                onClick = { onAction(ReviewAction.SetBrushRadius(BRUSH_SMALL)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_brush_medium),
                selected = state.brushRadius == BRUSH_MEDIUM,
                onClick = { onAction(ReviewAction.SetBrushRadius(BRUSH_MEDIUM)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_brush_large),
                selected = state.brushRadius == BRUSH_LARGE,
                onClick = { onAction(ReviewAction.SetBrushRadius(BRUSH_LARGE)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_erase_undo_stroke),
                enabled = state.blurStrokes.isNotEmpty(),
                onClick = { onAction(ReviewAction.UndoBlurStroke) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_erase_clear),
                enabled = state.blurStrokes.isNotEmpty(),
                onClick = { onAction(ReviewAction.ClearBlurStrokes) },
            )
            OsChip(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_cancel),
                onClick = { onAction(ReviewAction.CancelBlur) },
            )
        }
    }
}

/** A brush that could not keep its strokes says so on its own toolbar: the page's bar is not shown while a brush is on. */
@Composable
private fun BrushMessage(key: String?) {
    if (key != null) {
        Text(
            text = stringResource(messageFor(key)),
            color = OsTheme.colors.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp),
        )
    }
}

/**
 * The page as it will be saved, on the desk: fitted, never cropped by the box, with the paper's own shadow.
 *
 * ## The darkroom reveal (idea board 21)
 *
 * Choosing another filter develops the page: the new look is uncovered by a diagonal sweep with a faint band of light
 * at its edge, over the old one, like a print coming up in the tray. It waits for the new render to load, so the
 * sweep never uncovers an empty page, and it plays only for a change of filter: the sliders' live preview changes the
 * picture several times a second and simply keeps the last frame until the next one is ready.
 *
 * Under reduce motion the new look replaces the old one in place.
 */
@Composable
private fun ResultImage(path: String?, filterKey: String, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.os_feature_editor_impl_cd_result)
    val motion = OsTheme.motion.animationsEnabled
    val scope = rememberCoroutineScope()
    // The look before the filter changed, kept underneath while the new one is uncovered.
    var under by remember { mutableStateOf<String?>(null) }
    var lastLoaded by remember { mutableStateOf<String?>(null) }
    var armed by remember { mutableStateOf(false) }
    val sweep = remember { Animatable(1f) }
    val firstKey = remember { arrayOf(filterKey) }

    fun develop() {
        armed = false
        scope.launch {
            sweep.animateTo(1f, tween(REVEAL_MILLIS, easing = FastOutSlowInEasing))
            under = null
        }
    }

    LaunchedEffect(filterKey) {
        if (filterKey == firstKey[0] || !motion || lastLoaded == null) {
            firstKey[0] = filterKey
            return@LaunchedEffect
        }
        firstKey[0] = filterKey
        under = lastLoaded
        sweep.snapTo(0f)
        armed = true
        // A filter that renders to the very same file, or a render that never arrives, must not leave the new look hidden.
        delay(REVEAL_TIMEOUT_MILLIS)
        if (armed) develop()
    }

    Box(modifier.padding(horizontal = 28.dp, vertical = 14.dp), contentAlignment = Alignment.Center) {
        under?.let { old ->
            PageThumbnail(
                path = old,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                background = Color.Transparent,
            )
        }
        PageThumbnail(
            path = path,
            contentDescription = label,
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    val t = sweep.value
                    if (under == null || t >= 1f) {
                        drawContent()
                        return@drawWithContent
                    }
                    // The developed area: everything left of a diagonal that crosses the page from left to right.
                    val top = size.width * (REVEAL_OVERSHOOT * t)
                    val bottom = top - size.width * (REVEAL_OVERSHOOT - 1f)
                    val developed = Path().apply {
                        moveTo(0f, 0f)
                        lineTo(top, 0f)
                        lineTo(bottom, size.height)
                        lineTo(0f, size.height)
                        close()
                    }
                    clipPath(developed) { this@drawWithContent.drawContent() }
                    if (t > 0f) {
                        val a = Offset(top, 0f)
                        val b = Offset(bottom, size.height)
                        drawLine(Color.White.copy(alpha = 0.10f), a, b, strokeWidth = 34.dp.toPx())
                        drawLine(Color.White.copy(alpha = 0.18f), a, b, strokeWidth = 14.dp.toPx())
                        drawLine(Color.White.copy(alpha = 0.55f), a, b, strokeWidth = 2.dp.toPx())
                    }
                },
            contentScale = ContentScale.Fit,
            background = Color.Transparent,
            keepPrevious = true,
            onLoaded = { loaded ->
                lastLoaded = loaded
                if (armed && loaded != under) develop()
            },
        )
    }
}

/**
 * The tools under the page (R.11, R2): Retake, Rotate, Crop and Adjust, each a 48 dp target with a 13 sp label. Save is not here:
 * the one finishing action is on the summary past the last page.
 */
@Composable
private fun ReviewBar(
    messageKey: String?,
    currentPageId: PageId?,
    onAction: (ReviewAction) -> Unit,
    onRetake: (PageId) -> Unit,
    onAdjust: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(OsTheme.colors.outline))
        messageKey?.let { key ->
            Text(
                text = stringResource(messageFor(key)),
                color = OsTheme.colors.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ReviewTool(
                modifier = Modifier.weight(1f),
                icon = OsIcons.Camera,
                label = stringResource(R.string.os_feature_editor_impl_cd_retake),
                enabled = currentPageId != null,
                onClick = { currentPageId?.let { onRetake(it) } },
            )
            ReviewTool(
                modifier = Modifier.weight(1f),
                icon = OsIcons.Rotate,
                label = stringResource(R.string.os_feature_editor_impl_cd_rotate),
                onClick = { onAction(ReviewAction.RotateClockwise) },
            )
            ReviewTool(
                modifier = Modifier.weight(1f),
                icon = OsIcons.Crop,
                label = stringResource(R.string.os_feature_editor_impl_crop),
                enabled = currentPageId != null,
                onClick = { onAction(ReviewAction.EnterCrop) },
            )
            ReviewTool(
                modifier = Modifier.weight(1f),
                icon = OsIcons.Sliders,
                label = stringResource(R.string.os_feature_editor_impl_adjust),
                onClick = onAdjust,
            )
            // Done leaves the page review for the summary, where the one Save is: a one-page scan needs no hidden swipe.
            ReviewTool(
                modifier = Modifier.weight(1f),
                icon = OsIcons.Check,
                label = stringResource(R.string.os_feature_editor_impl_to_summary),
                onClick = { onAction(ReviewAction.ShowSummary) },
            )
        }
    }
}

/** One tool in the bar: a 24 dp line icon over a 13 sp label, at least 48 dp tall. */
@Composable
private fun ReviewTool(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val color = if (enabled) OsTheme.colors.inkMuted else OsTheme.colors.inkFaint
    var taps by remember { mutableIntStateOf(0) }
    Column(
        modifier
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button) {
                taps++
                onClick()
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        OsIcon(
            icon,
            contentDescription = null,
            tint = color,
            play = taps,
            modifier = Modifier.size(24.dp),
        )
        Text(
            text = label,
            color = color,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** What the crop view offers: where to put the corners, in one tap each (FR-EDT-001). */
@Composable
private fun CropToolbar(state: ReviewUiState, onAction: (ReviewAction) -> Unit) {
    // Said only once the detector has looked and found no page, so the person knows to drag the corners by hand.
    val noEdges = state.edgesSearched && state.detectedQuad == null
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(
                if (noEdges) R.string.os_feature_editor_impl_crop_auto_none else R.string.os_feature_editor_impl_crop_hint,
            ),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_auto),
                onClick = { onAction(ReviewAction.AutoCrop) },
                enabled = state.detectedQuad != null,
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_full),
                onClick = { onAction(ReviewAction.FullCrop) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_cd_reset),
                onClick = { onAction(ReviewAction.ResetCrop) },
            )
            // Words, not a bare "+"; Cancel is the header's Back (and the system's), so it is not repeated here at the edge.
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_cd_expand),
                onClick = { onAction(ReviewAction.ExpandCrop) },
            )
        }
    }
}

private fun messageFor(key: String): Int = when (key) {
    "error_recipe_write" -> R.string.os_feature_editor_impl_error_save
    "error_render_failed" -> R.string.os_feature_editor_impl_error_render
    "error_delete_failed" -> R.string.os_feature_editor_impl_error_delete
    ERROR_BRUSH_FULL -> R.string.os_feature_editor_impl_error_brush_full
    ERROR_WAND_TOO_MUCH -> R.string.os_feature_editor_impl_error_wand_too_much
    ERROR_PAGE_TOO_LARGE -> R.string.os_feature_editor_impl_error_page_too_large
    else -> R.string.os_feature_editor_impl_crop_hint
}

@Composable
private fun undoMessage(operation: UndoToken.Operation): String = stringResource(
    when (operation) {
        UndoToken.Operation.ROTATE -> R.string.os_feature_editor_impl_undo_rotate
        UndoToken.Operation.RESET -> R.string.os_feature_editor_impl_undo_reset
        UndoToken.Operation.MOVE -> R.string.os_feature_editor_impl_undo_move
        UndoToken.Operation.DUPLICATE -> R.string.os_feature_editor_impl_undo_duplicate
        UndoToken.Operation.CROP -> R.string.os_feature_editor_impl_undo_crop
        UndoToken.Operation.DELETE -> R.string.os_feature_editor_impl_undo_delete
        UndoToken.Operation.FILTER -> R.string.os_feature_editor_impl_undo_filter
        UndoToken.Operation.CLEANUP -> R.string.os_feature_editor_impl_undo_cleanup
    },
)

/**
 * The two route arguments, as the CreationExtras an assisted ViewModel reads.
 *
 * `START_PAGE_ID` is set only when there is a page: a `CreationExtras` slot holds a non-null value, so "no start page" is the
 * absence of the key, and the ViewModel reads it back as null either way.
 */
private fun reviewExtras(documentId: DocumentId, startPageId: PageId?): CreationExtras =
    MutableCreationExtras().apply {
        set(ReviewViewModel.DOCUMENT_ID, documentId)
        if (startPageId != null) set(ReviewViewModel.START_PAGE_ID, startPageId)
    }

/** How long the appearance must stop changing before it is committed and rendered. */
private const val APPEARANCE_SETTLE_MS = 400L

/** How long the darkroom sweep takes to cross the page. */
private const val REVEAL_MILLIS = 640

/** The longest the sweep waits for a new render before uncovering whatever is there. */
private const val REVEAL_TIMEOUT_MILLIS = 1600L

/** How far past the page the sweep's top runs, so its slanted edge clears the bottom corner too. */
private const val REVEAL_OVERSHOOT = 1.3f

/** How much of the accent a blur stroke's band covers the page with, so the picture under it still shows. */
private const val BLUR_SHADE_ALPHA = 0.45f

/** How wide the fade is at the edge of the filter chips where more of the row is behind it. */
private val CHIP_FADE: Dp = 28.dp

/** How far in from each edge the page in front sits, so the pages before and after show their edges. */
private val STACK_INSET: Dp = 36.dp

/** The gap between pages in the stack. */
private val STACK_SPACING: Dp = 8.dp

/** How much smaller a page looked at is, per page away from the one in front. */
private const val STACK_SHRINK = 0.08f

/** How far a page looked at leans, in degrees, per page away. */
private const val STACK_LEAN = 5f

/** How much a page looked at fades, per page away. */
private const val STACK_FADE = 0.35f

/** The most pages the summary fans out. */
private const val FAN_MAX = 3

/** The angle between two fanned pages, in degrees. */
private const val FAN_ANGLE = 7f

/** The radius of a page dot at most, and the scale of the one in front. */
private val DOT_RADIUS: Dp = 4.dp
private const val FRONT_DOT_SCALE = 1.3f

/** The largest a page's picture may be zoomed. */
private const val MAX_SCALE = 4f
