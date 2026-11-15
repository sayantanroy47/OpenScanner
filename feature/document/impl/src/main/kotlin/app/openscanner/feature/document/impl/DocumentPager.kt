// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.designsystem.component.osSkeleton
import app.openscanner.core.designsystem.motion.SharedKeys
import app.openscanner.core.designsystem.motion.osSharedElement
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.ui.PageThumbnail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * The pages as one large page at a time (Milestone R D2): a pager at near full width, where the next page waits at the edge and a
 * page pinches to zoom. The page the pager settles on is the screen's current page, so the text, Edit and the filmstrip follow it.
 *
 * Lazy and keyed by page, so a document of 300 pages decodes only the pages on screen.
 */
@Composable
internal fun DocumentPages(
    documentId: String,
    pages: List<Page>,
    currentIndex: Int,
    onPageSettled: (Int) -> Unit,
    onEdit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val lastIndex = (pages.size - 1).coerceAtLeast(0)
    val pagerState = rememberPagerState(
        initialPage = currentIndex.coerceIn(0, lastIndex),
        pageCount = { pages.size },
    )
    val settle by rememberUpdatedState(onPageSettled)
    val count by rememberUpdatedState(pages.size)
    // The screen moves the pager when its current page changes from elsewhere: the filmstrip, the grid, a move, a deleted page.
    LaunchedEffect(currentIndex, pages.size) {
        val target = currentIndex.coerceIn(0, lastIndex)
        if (pages.isNotEmpty() && pagerState.currentPage != target) {
            pagerState.animateScrollToPage(target)
        }
    }
    // The pager reports the page the person settled on, so the screen's current page is the one on screen.
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { settled -> if (count > 0) settle(settled) }
    }
    if (pages.isEmpty()) return
    HorizontalPager(
        state = pagerState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 14.dp),
        pageSpacing = 12.dp,
        key = { index -> pages.getOrNull(index)?.id?.value ?: index },
    ) { index ->
        val page = pages.getOrNull(index)
        if (page != null) {
            PinchPage(
                page = page,
                // The first page is the cover the library card grows into, so the shared element lands here (idea board 25).
                coverKey = if (index == 0) documentId else null,
                onDoubleTap = { onEdit(page.id.value) },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * One page at full size, pinch-zoomable: two fingers zoom and pan, and once zoomed a finger pans; at normal size a one-finger swipe is
 * left to the pager to turn the page. A double tap opens the page for editing, as it always has.
 */
@Composable
private fun PinchPage(
    page: Page,
    coverKey: String?,
    onDoubleTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The render only: until the pipeline has cropped and straightened the page, the page is a skeleton, never the uncropped original (A8-009).
    val path = largePagePicture(page)
    val bitmap by produceState<ImageBitmap?>(null, path) {
        value = if (path == null) {
            null
        } else {
            withContext(Dispatchers.IO) {
                DecodedPages.load(path, DECODE_EDGE) { UprightBitmap.decodeFile(path, maxEdge = DECODE_EDGE)?.asImageBitmap() }
            }
        }
    }
    var scale by remember(page.id) { mutableFloatStateOf(1f) }
    var offset by remember(page.id) { mutableStateOf(Offset.Zero) }
    var box by remember(page.id) { mutableStateOf(IntSize.Zero) }
    // Past DETAIL_ZOOM_AT the page is decoded again at a larger edge, so small print stays sharp when the person zooms in. The
    // detail is dropped when the scale comes back under the threshold or the page leaves the composition, and the decode is
    // restarted (the old one cancelled) only when the page, the picture or that threshold changes, not on every pinch frame.
    val zoomed by remember(page.id) { derivedStateOf { scale > DETAIL_ZOOM_AT } }
    val detail by produceState<ImageBitmap?>(null, path, zoomed) {
        value = null
        if (path == null || !zoomed) return@produceState
        value = withContext(Dispatchers.IO) {
            val (width, height) = UprightBitmap.sizeOf(path) ?: return@withContext null
            // Never above the source: a source no bigger than the base decode is already as sharp as it can be.
            val edge = minOf(DETAIL_EDGE, maxOf(width, height))
            if (edge <= DECODE_EDGE) return@withContext null
            DecodedPages.load(path, edge) { UprightBitmap.decodeFile(path, maxEdge = edge)?.asImageBitmap() }
        }
    }
    val pageLabel = stringResource(R.string.os_feature_document_impl_cd_page, page.index + 1)
    val image = detail ?: bitmap
    Box(
        modifier
            .fillMaxSize()
            .onSizeChanged { box = it }
            .pointerInput(page.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val multi = event.changes.size > 1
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
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(page.id) {
                detectTapGestures(onDoubleTap = { onDoubleTap() })
            },
        contentAlignment = Alignment.Center,
    ) {
        if (image == null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(vertical = 8.dp)
                    .osSkeleton(RoundedCornerShape(6.dp)),
            )
        } else {
            Image(
                bitmap = image,
                contentDescription = pageLabel,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(vertical = 8.dp)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
                    .then(if (coverKey != null) Modifier.osSharedElement(SharedKeys.cover(coverKey)) else Modifier),
            )
        }
    }
}

/**
 * The filmstrip under the page (Milestone R D2): every page as a small picture, the current one ringed and a selected one ringed in
 * saffron. A tap goes to the page. A long press selects it; a long press that moves reorders it, the page following the finger and
 * landing where it is let go, as the grid does.
 */
@Composable
internal fun DocumentFilmstrip(
    pages: List<Page>,
    currentIndex: Int,
    selected: Set<PageId>,
    onGoTo: (Int) -> Unit,
    onToggle: (PageId) -> Unit,
    onMove: (PageId, Int) -> Unit,
    onRotate: (PageId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val rotateLabel = stringResource(R.string.os_feature_document_impl_cd_rotate)
    val earlierLabel = stringResource(R.string.os_feature_document_impl_move_left)
    val laterLabel = stringResource(R.string.os_feature_document_impl_move_right)
    var dragId by remember { mutableStateOf<PageId?>(null) }
    var dragDx by remember { mutableFloatStateOf(0f) }
    val slop = LocalViewConfiguration.current.touchSlop
    // Keep the current page in view as the pager moves; the strip does not move for a page that is already showing.
    LaunchedEffect(currentIndex, pages.size) {
        if (pages.isNotEmpty()) {
            val target = currentIndex.coerceIn(0, pages.size - 1)
            if (listState.layoutInfo.visibleItemsInfo.none { it.index == target }) {
                listState.animateScrollToItem(target)
            }
        }
    }
    LazyRow(
        state = listState,
        modifier = modifier.fillMaxWidth().height(FILMSTRIP_HEIGHT),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(items = pages, key = { _, page -> page.id.value }) { index, page ->
            val isCurrent = index == currentIndex
            val isSelected = page.id in selected
            val isDragged = dragId == page.id
            val pageLabel = stringResource(R.string.os_feature_document_impl_cd_page, index + 1)
            val ring = when {
                isSelected -> OsTheme.colors.accent
                isCurrent -> OsTheme.colors.ink
                else -> null
            }
            val thumb = page.thumbPath
            Box(
                Modifier
                    .width(FILMSTRIP_THUMB_WIDTH)
                    .height(FILMSTRIP_THUMB_HEIGHT)
                    .graphicsLayer { translationX = if (isDragged) dragDx else 0f }
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(role = Role.Button, onClick = { onGoTo(index) })
                    // The gesture reads this page's index when it ends, and a move changes that index while the page keeps
                    // its id, so the gesture is restarted with the index or the next drag starts from the old slot.
                    .pointerInput(page.id, index) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                dragId = page.id
                                dragDx = 0f
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                dragDx += amount.x
                            },
                            onDragEnd = {
                                val moved = abs(dragDx) >= slop
                                val from = index
                                if (!moved) {
                                    onToggle(page.id)
                                } else {
                                    val to = filmstripTarget(listState, from, dragDx)
                                    if (to != from) onMove(page.id, to - from)
                                }
                                dragId = null
                                dragDx = 0f
                            },
                            onDragCancel = {
                                dragId = null
                                dragDx = 0f
                            },
                        )
                    }
                    .semantics {
                        contentDescription = pageLabel
                        this.selected = isSelected
                        // A screen reader can turn, and move a page, without a long press (the grid offers the same).
                        customActions = buildList {
                            add(
                                CustomAccessibilityAction(rotateLabel) {
                                    onRotate(page.id)
                                    true
                                },
                            )
                            if (index > 0) {
                                add(
                                    CustomAccessibilityAction(earlierLabel) {
                                        onMove(page.id, -1)
                                        true
                                    },
                                )
                            }
                            if (index < pages.size - 1) {
                                add(
                                    CustomAccessibilityAction(laterLabel) {
                                        onMove(page.id, 1)
                                        true
                                    },
                                )
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (thumb == null) {
                    Box(Modifier.fillMaxSize().osSkeleton(RoundedCornerShape(4.dp)))
                } else {
                    PageThumbnail(
                        path = thumb,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        // The whole page, as the page above shows it. Cropped to fill the upright cell, a card or any page on its
                        // side showed only its middle: a few cut letters (round 4).
                        contentScale = ContentScale.Fit,
                    )
                }
                if (ring != null) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(4.dp))
                            .border(2.dp, ring, RoundedCornerShape(4.dp)),
                    )
                }
            }
        }
    }
}

/**
 * The index a filmstrip page would land on if it were let go now: the item whose span holds the held page's centre, moved by [dx].
 * It is the page's own index when nothing else is under it, so a drop beside itself changes nothing.
 */
private fun filmstripTarget(state: LazyListState, from: Int, dx: Float): Int {
    val items = state.layoutInfo.visibleItemsInfo
    val self = items.firstOrNull { it.index == from } ?: return from
    val centre = self.offset + self.size / 2f + dx
    return items.firstOrNull { centre >= it.offset && centre < it.offset + it.size }?.index ?: from
}

/**
 * The picture the large page shows: the page's render, which carries the crop and the straightening. Null until the render exists,
 * and the large page then shows a skeleton. It never falls back to the original: a photo shown as the page is the uncropped, tilted
 * capture the person did not ask to see (A8-009). A failed render is said by the document's Try again chip.
 */
internal fun largePagePicture(page: Page): String? = page.renderPath

private const val DECODE_EDGE = 2000
private const val MAX_SCALE = 5f

/** The longest edge a zoomed page is decoded at (a page at 4096 px is about 47 MB as ARGB), and the scale past which it is. */
private const val DETAIL_EDGE = 4096
private const val DETAIL_ZOOM_AT = 2f
private val FILMSTRIP_HEIGHT = 84.dp
private val FILMSTRIP_THUMB_WIDTH = 52.dp
private val FILMSTRIP_THUMB_HEIGHT = 72.dp
