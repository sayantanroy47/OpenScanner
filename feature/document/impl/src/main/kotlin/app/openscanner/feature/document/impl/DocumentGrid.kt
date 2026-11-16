// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import android.net.Uri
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.designsystem.component.osSkeleton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.motion.SharedKeys
import app.openscanner.core.designsystem.motion.osSharedElement
import app.openscanner.core.designsystem.theme.HapticCue
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.rememberOsHaptics
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.ui.DRAG_OUT_PAGE_MIME
import app.openscanner.core.ui.LocalDragOutSource
import app.openscanner.core.ui.PageRoute
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.followPress
import app.openscanner.core.ui.routePage
import app.openscanner.core.ui.startDragOut

/**
 * All the pages at once, in [PAGE_COLUMNS] columns (Milestone R D1 grid, D2's grid toggle). A tap shows a page, a second tap opens it in
 * the editor, a long press selects it and a long press that moves drags it to a new place. A page still rendering is a skeleton cell, and
 * the last cell is the tokenised "Add pages" tile, so nothing here is drawn in a colour that fails in dark mode.
 *
 * Lazy and keyed by page, so the grid of a 300-page document lays out only the cells on screen.
 */
@Composable
internal fun DocumentGrid(
    documentId: String,
    pages: List<Page>,
    currentIndex: Int,
    selected: Set<PageId>,
    retake: Set<PageId>,
    selectionMode: Boolean,
    onGoTo: (Int) -> Unit,
    onEdit: (String) -> Unit,
    onToggle: (PageId) -> Unit,
    onMove: (PageId, Int) -> Unit,
    onRotate: (PageId) -> Unit,
    onAddPages: () -> Unit,
    modifier: Modifier = Modifier,
    bottomPadding: Dp = 0.dp,
) {
    val gridState = rememberLazyGridState()
    var dragging by remember { mutableStateOf<PageId?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    // Pages with weight (idea board 23): where the held page would land if it were let go now, so the others can step
    // aside before the drop rather than jump after it. -1 while nothing is held.
    var dragTarget by remember { mutableIntStateOf(-1) }
    var dragFrom by remember { mutableIntStateOf(-1) }
    val haptics = rememberOsHaptics()
    // The order changes when the move lands; until then the stepped-aside pages keep their places.
    LaunchedEffect(pages.map { it.id }) {
        if (dragging == null) {
            dragTarget = -1
            dragFrom = -1
        }
    }
    // The pages deal out from the cover when the grid opens (idea board 25): one beat each, once.
    val dealMotion = OsTheme.motion.animationsEnabled
    val deal = remember { Animatable(if (dealMotion) 0f else 1f) }
    LaunchedEffect(pages.isNotEmpty()) {
        if (pages.isNotEmpty() && deal.value < 1f) {
            deal.animateTo(1f, tween(DEAL_MILLIS + DEAL_STAGGER_MILLIS * minOf(pages.size, DEAL_MAX_STEPS)))
        }
    }
    // The grid's area in the window: a mouse drag that leaves it drags a page out of the app (FR-UX-014).
    var gridBounds by remember { mutableStateOf<Rect?>(null) }
    val dragSource = LocalDragOutSource.current
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(PAGE_COLUMNS),
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { gridBounds = it.boundsInRoot() },
        // Room for the floating bar over the sheet's peek.
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 12.dp, bottom = bottomPadding),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        itemsIndexed(
            items = pages,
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
                    slotDelta(gridState, from = index, to = stepTo)
                },
                animationSpec = spring(dampingRatio = 0.62f, stiffness = 520f),
                label = "pageStep",
            )
            PageCell(
                page = page,
                position = index,
                total = pages.size,
                pageUri = { dragSource?.pageUri(documentId, page.id.value) },
                gridRect = { gridBounds },
                isCurrent = index == currentIndex,
                isSelected = page.id in selected,
                retake = page.id in retake,
                isDragged = isDragged,
                // A lambda, read in the draw phase: each drag frame moves the held page without recomposing every visible cell.
                dragOffset = { if (isDragged) dragOffset else shift },
                selectionMode = selectionMode,
                // The first page is the cover the library card grows into (idea board 25).
                coverKey = if (index == 0) documentId else null,
                deal = { dealFraction(deal.value, index) },
                dealFrom = { slotDelta(gridState, from = index, to = 0) },
                modifier = Modifier
                    .zIndex(if (isDragged) 2f else 0f)
                    .animateItem(fadeInSpec = null, fadeOutSpec = null),
                onOpen = {
                    // The first tap shows the page; a second opens it for editing.
                    if (index == currentIndex) {
                        onEdit(page.id.value)
                    } else {
                        onGoTo(index)
                    }
                },
                onToggle = { onToggle(page.id) },
                onDragStart = {
                    dragging = page.id
                    dragOffset = Offset.Zero
                    dragFrom = index
                    dragTarget = index
                    haptics.perform(HapticCue.SNAP)
                },
                onDrag = { delta ->
                    dragOffset += delta
                    val to = dropIndex(gridState, from = index, offset = dragOffset, pages = pages.size)
                    if (to != dragTarget && to >= 0) {
                        dragTarget = to
                        haptics.perform(HapticCue.SNAP)
                    }
                },
                onDragEnd = { cancelled ->
                    val info = gridState.layoutInfo.visibleItemsInfo
                    val self = info.firstOrNull { it.index == index }
                    if (self != null && !PageReorder.isTap(dragOffset.x, dragOffset.y, TAP_SLOP_PX)) {
                        val cells = info
                            .filter { it.index in 0 until pages.size }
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
                        val to = PageReorder.target(cells, centre.x, centre.y, index)
                        if (to != index) {
                            haptics.perform(HapticCue.DROP)
                            onMove(page.id, to - index)
                        } else {
                            dragTarget = -1
                            dragFrom = -1
                        }
                    } else {
                        if (!cancelled) onToggle(page.id)
                        dragTarget = -1
                        dragFrom = -1
                    }
                    dragging = null
                    dragOffset = Offset.Zero
                },
                onMove = { delta -> onMove(page.id, delta) },
                onRotate = { onRotate(page.id) },
            )
        }
        if (pages.isNotEmpty()) {
            item(key = "add") { AddPageCell(onClick = onAddPages) }
        }
    }
}

@Composable
private fun PageCell(
    page: Page,
    position: Int,
    total: Int,
    isCurrent: Boolean,
    isSelected: Boolean,
    isDragged: Boolean,
    /** Read in the draw phase (a layer lambda), so a drag frame does not recompose the cell. */
    dragOffset: () -> Offset,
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
    /** The grid's area in the window, read while a mouse drag is routed; null means the grid is not measured yet. */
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
            val drag = dragOffset()
            translationX = drag.x + from.x * (1f - d)
            translationY = drag.y + from.y * (1f - d)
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
                .background(Color.White)
                // Keyed on the position too: onOpen goes to the slot the page is in, and a move changes that slot.
                .pointerInput(page.id, selectionMode, isCurrent, position) {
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
                                        pageUri()?.let {
                                            startDragOut(
                                                view,
                                                listOf(it),
                                                DRAG_OUT_PAGE_MIME,
                                                dragLabel,
                                                thumbSize.width,
                                                thumbSize.height,
                                                paper,
                                            )
                                        }
                                        false
                                    }

                                    PageRoute.NONE -> {
                                        false
                                    }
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
                                        pageUri()?.let {
                                            startDragOut(
                                                view,
                                                listOf(it),
                                                DRAG_OUT_PAGE_MIME,
                                                dragLabel,
                                                thumbSize.width,
                                                thumbSize.height,
                                                paper,
                                            )
                                        }
                                        false
                                    }

                                    PageRoute.NONE -> {
                                        false
                                    }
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
            // A page whose picture is still being made shows a skeleton cell, not an empty paper square (Milestone R, D2).
            val thumb = page.thumbPath
            if (thumb == null) {
                Box(Modifier.matchParentSize().osSkeleton(RoundedCornerShape(4.dp)))
            } else {
                PageThumbnail(
                    path = thumb,
                    contentDescription = null,
                    modifier = Modifier.matchParentSize(),
                    // The whole page, not a crop of it: a page turned on its side cropped into this upright tile looked unturned.
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.TopCenter,
                )
            }
            if (retake) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(OsTheme.colors.warning),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = OsIcons.Warning,
                        contentDescription = null,
                        tint = Color.White,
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

/** The page index a page held at [from] and moved by [offset] would land on, as [PageReorder.target] decides. */
private fun dropIndex(state: LazyGridState, from: Int, offset: Offset, pages: Int): Int {
    val info = state.layoutInfo.visibleItemsInfo
    val self = info.firstOrNull { it.index == from } ?: return from
    val cells = info
        .filter { it.index in 0 until pages }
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

/** The board's "Add pages" tile at the end of the pages: more pages from the camera. Its dashed rule is the ink colour at low alpha. */
@Composable
private fun AddPageCell(onClick: () -> Unit) {
    val label = stringResource(R.string.os_feature_document_impl_add_pages)
    val rule = OsTheme.colors.ink.copy(alpha = 0.3f)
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
                        color = rule,
                        cornerRadius = CornerRadius(4.dp.toPx()),
                        style = Stroke(
                            width = 1.5.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(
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
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private const val PAGE_COLUMNS = 3
private const val TAP_SLOP_PX = 16f
private const val DRAG_ALPHA = 0.85f

/** One page's deal from the cover, the beat between two pages, and how many beats before the rest come together. */
private const val DEAL_MILLIS = 420
private const val DEAL_STAGGER_MILLIS = 55
private const val DEAL_MAX_STEPS = 8
