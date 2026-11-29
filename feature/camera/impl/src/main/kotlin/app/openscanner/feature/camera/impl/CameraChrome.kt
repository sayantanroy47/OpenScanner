// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.CameraChrome
import app.openscanner.core.designsystem.component.OrbShutter
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.PaperStack
import app.openscanner.core.designsystem.component.cameraChrome
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.motion.AutoCaptureRing
import app.openscanner.core.designsystem.motion.SharedKeys
import app.openscanner.core.designsystem.motion.osSharedElement
import app.openscanner.core.designsystem.motion.rememberAutoCaptureProgress
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.CameraState
import app.openscanner.core.model.CapturedPage
import app.openscanner.core.model.PageId
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.feature.camera.contract.CaptureMode
import app.openscanner.feature.editor.api.reviewPageSharedKey

/**
 * The camera's controls (Milestone R, R.10, the C1 call).
 *
 * Top: Close, the auto-capture state, Camera settings and the torch, every one 48dp. Bottom: a frosted sheet carrying the
 * carousel of five modes with More modes after them, the page stack, the shutter and Done. The settings and the other modes
 * open in sheets, so the viewfinder itself stays clear. The camera is always frosted glass (ARD 6): over a live preview a
 * blur is both the most expensive and the least legible choice.
 */
@Composable
internal fun CameraTopBar(
    state: CameraUiState,
    onAction: (CameraAction) -> Unit,
    onClose: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    settingsOpen: Boolean = false,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        CamCircleButton(
            icon = OsIcons.Close,
            contentDescription = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_close),
            onClick = onClose,
        )
        Spacer(Modifier.weight(1f))
        if (state.firstRun) {
            // The first scan says where the page goes, and has no auto-capture control to offer yet.
            Row(
                Modifier
                    .height(48.dp)
                    .cameraChrome(RoundedCornerShape(percent = 50))
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.os_feature_camera_impl_stays_on_phone),
                    color = CameraChrome.ink,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
        } else if (!state.readsBarcodes && state.offersAutoCapture) {
            // The board's auto-capture pill: a dot (saffron while armed) and the state in words.
            Row(
                Modifier
                    .height(48.dp)
                    .cameraChrome(RoundedCornerShape(percent = 50))
                    .clickable(role = Role.Switch) { onAction(CameraAction.ToggleAutoCapture) }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (state.autoCapture) OsTheme.colors.accentFill else OsTheme.colors.onGlassMuted),
                )
                Text(
                    text = stringResource(
                        if (state.autoCapture) {
                            R.string.os_feature_camera_impl_auto_on
                        } else {
                            R.string.os_feature_camera_impl_auto_off
                        },
                    ),
                    color = CameraChrome.ink,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        if (!state.firstRun) {
            // Grid, level, lens, stacks and the shutter sound live in one sheet behind this button.
            CamCircleButton(
                icon = OsIcons.Sliders,
                contentDescription = stringResource(R.string.os_feature_camera_impl_more_controls),
                onClick = onOpenSettings,
                selected = settingsOpen,
            )
            Spacer(Modifier.width(8.dp))
        }
        // A device without a flash has no light for the button to switch on, so the button is not offered there.
        if ((state.camera as? CameraState.Previewing)?.torchAvailable != false) {
            val torchOn = state.session?.torchOn == true
            CamCircleButton(
                icon = OsIcons.Flash,
                contentDescription = stringResource(R.string.os_feature_camera_impl_torch),
                onClick = { onAction(CameraAction.ToggleTorch) },
                selected = torchOn,
                stateLabel = stringResource(
                    if (torchOn) R.string.os_feature_camera_impl_state_on else R.string.os_feature_camera_impl_state_off,
                ),
            )
        }
    }
}

@Composable
private fun CamCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    selected: Boolean = false,
    /** For a control that switches something on or off: the state, read after the name, so TalkBack says which it is. */
    stateLabel: String? = null,
) {
    Box(
        Modifier
            .size(48.dp)
            .cameraChrome(CircleShape)
            .then(if (selected) Modifier.background(CameraChrome.ink) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                this.contentDescription = contentDescription
                if (stateLabel != null) stateDescription = stateLabel
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) CameraChrome.onInk else CameraChrome.ink,
            modifier = Modifier.size(21.dp),
        )
    }
}

/** The frosted sheet at the bottom of the viewfinder. */
@Composable
internal fun CameraBottomSheet(
    state: CameraUiState,
    glass: GlassState,
    thumbnails: Map<PageId, String>,
    onAction: (CameraAction) -> Unit,
    onOpenBarcodeHistory: () -> Unit,
    onOpenMoreModes: () -> Unit,
    modifier: Modifier = Modifier,
    /** Where the tray's stack is on the screen, for the page lift to land on (idea board 19). */
    onTrayBounds: (Rect) -> Unit = {},
    /**
     * The controls on the trailing edge, as a panel, rather than along the bottom: a landscape window (ChromeOS, DeX,
     * a phone turned sideways) has the width for a column and not the height for a bar (FR-UX-008). The caller places
     * it.
     */
    side: Boolean = false,
    /**
     * Whether the page is ready for auto-capture, read only by the shutter's countdown (A1b-019): a per-frame value, passed
     * as a function of a derived state so a frame does not recompose the sheet.
     */
    readyToCapture: () -> Boolean = { false },
) {
    var trayOpen by remember { mutableStateOf(false) }
    val pages = state.session?.pages.orEmpty()
    GlassSurface(
        state = glass,
        modifier = if (side) modifier.width(SIDE_PANEL_WIDTH) else modifier.fillMaxWidth(),
        shape = if (side) {
            RoundedCornerShape(topStart = SHEET_RADIUS, bottomStart = SHEET_RADIUS)
        } else {
            RoundedCornerShape(topStart = SHEET_RADIUS, topEnd = SHEET_RADIUS)
        },
        tierOverride = GlassTier.FROSTED,
    ) {
        Column(Modifier.navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 10.dp)) {
            if (state.readsBarcodes) {
                // No shutter, no pages, no tray: the mode row, and the log of what was read.
                CarouselRow(state = state, onAction = onAction, onOpenMoreModes = onOpenMoreModes)
                Spacer(Modifier.height(8.dp))
                OsChip(
                    text = stringResource(R.string.os_feature_camera_impl_barcode_history),
                    onClick = onOpenBarcodeHistory,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
                Spacer(Modifier.height(8.dp))
                return@Column
            }
            if (trayOpen && pages.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                PageTray(
                    pages = pages,
                    thumbnails = thumbnails,
                    focusedPageId = state.focusedPageId,
                    quality = state.quality,
                    unsettled = state.unsettledPageIds,
                    problems = state.pageProblems,
                    onAction = onAction,
                )
            }
            if (!state.firstRun) {
                Spacer(Modifier.height(8.dp))
                CarouselRow(state = state, onAction = onAction, onOpenMoreModes = onOpenMoreModes)
            }
            // The viewfinder's own notes, above the shutter: the book's pages, and the backs once the fronts are taken.
            val book = state.activeModeId == BOOK_MODE || state.activeModeId == BOOK_RTL_MODE
            val backsNow = !state.firstRun && state.duplexPhase == DuplexPhase.FRONTS && state.addedCount > 0
            if (book || backsNow) {
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (book) {
                        val (first, last) = BookCounter.nextSpread(state.bookStartPage, state.addedCount)
                        OsChip(
                            text = stringResource(R.string.os_feature_camera_impl_book_pages, first, last),
                            onClick = { onAction(CameraAction.EditBookStart(true)) },
                        )
                    }
                    if (book && backsNow) Spacer(Modifier.width(8.dp))
                    if (backsNow) {
                        OsChip(
                            text = stringResource(R.string.os_feature_camera_impl_now_the_backs),
                            onClick = { onAction(CameraAction.StartDuplexBacks) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    PageStack(
                        pages = pages,
                        thumbnail = pages.lastOrNull()?.let { trayPicture(it, thumbnails) },
                        working = pages.lastOrNull()?.id?.let { it in state.unsettledPageIds } == true,
                        onClick = { trayOpen = !trayOpen },
                        modifier = Modifier.onGloballyPositioned { onTrayBounds(it.boundsInWindow()) },
                    )
                }
                ShutterButton(
                    state = state,
                    readyToCapture = readyToCapture,
                    onClick = { onAction(CameraAction.Shutter) },
                )
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    if (state.canFinish) {
                        DoneButton(onClick = { onAction(CameraAction.Finish) })
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

/**
 * The carousel of the modes on it, in the order the person pinned them, then the sixth stop. The stop reads "More modes"
 * and opens the sheet; when the mode in use is not on the carousel (chosen from the sheet), it reads that mode's name, so the
 * mode in use is never hidden.
 */
@Composable
private fun CarouselRow(
    state: CameraUiState,
    onAction: (CameraAction) -> Unit,
    onOpenMoreModes: () -> Unit,
) {
    val carousel = state.pinnedModeIds.mapNotNull { id -> state.modes.firstOrNull { it.id == id } }
    val offCarousel = state.modes.firstOrNull { it.id == state.activeModeId }
        ?.takeIf { mode -> state.pinnedModeIds.none { it == mode.id } }
    ModeRow(
        modes = carousel,
        activeModeId = state.activeModeId,
        onPick = { onAction(CameraAction.SelectMode(it)) },
        moreLabel = offCarousel?.let { modeTitle(it.id) } ?: stringResource(R.string.os_feature_camera_impl_more_modes),
        moreSelected = offCarousel != null,
        onMore = onOpenMoreModes,
    )
}

/**
 * The scan modes, one row above the shutter, as the Camera artboard draws it: a radio group of labels with the chosen
 * one bright and a dot under it, kept in the middle of the row (M1 1.7-01). One swipe reaches any neighbour, and a tap
 * chooses. The labels are the modes' own titles, so a mode added by a module appears without this file changing.
 */
@Composable
internal fun ModeRow(
    modes: List<CaptureMode>,
    activeModeId: String,
    onPick: (String) -> Unit,
    moreLabel: String,
    moreSelected: Boolean,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (modes.isEmpty()) return
    val listState = rememberLazyListState()
    val index = if (moreSelected) {
        modes.size
    } else {
        modes.indexOfFirst { it.id == activeModeId }.coerceAtLeast(0)
    }
    LaunchedEffect(index, modes.size) {
        // Bring the chosen label into view, then slide it to the middle of the row, where the artboard keeps it.
        listState.animateScrollToItem(index)
        val info = listState.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return@LaunchedEffect
        val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2
        listState.animateScrollBy((item.offset + item.size / 2 - middle).toFloat())
    }
    val group = stringResource(R.string.os_feature_camera_impl_mode_group)
    LazyRow(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = group }
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(items = modes, key = { it.id }) { mode ->
            ModeStop(
                label = modeTitle(mode.id),
                selected = mode.id == activeModeId && !moreSelected,
                onClick = { onPick(mode.id) },
            )
        }
        item(key = MORE_STOP_KEY) {
            ModeStop(label = moreLabel, selected = moreSelected, onClick = onMore, isButton = true)
        }
    }
}

/** One stop of the carousel: the label, and a dot under the chosen one. At least 48dp tall, so it is easy to hit. */
@Composable
private fun ModeStop(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    isButton: Boolean = false,
) {
    val tap = if (isButton) {
        Modifier.clickable(role = Role.Button, onClick = onClick).semantics { this.selected = selected }
    } else {
        Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(percent = 50))
            .then(tap)
            .padding(horizontal = 10.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = label,
            color = CameraChrome.ink.copy(alpha = if (selected) 1f else MODE_DIM_ALPHA),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
        )
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier
                .size(4.dp)
                .clip(CircleShape)
                .background(if (selected) OsTheme.colors.accentFill else OsTheme.colors.accentFill.copy(alpha = 0f)),
        )
    }
}

// The modes not chosen are dimmed, and still readable: at 0.5 they measured 3.9 to 4.4 to 1 over the chrome, under the 4.5 WCAG
// asks of text this size; at 0.62 they are about 5 to 1 on the lightest chrome measured.
private const val MODE_DIM_ALPHA = 0.62f
private const val MORE_STOP_KEY = "more_modes"
private const val BOOK_MODE = "book"
private const val BOOK_RTL_MODE = "book_rtl"

/**
 * The shutter is the Scan orb itself in a white ring (idea board 18): the orb tapped on the library travels down into
 * the viewfinder as a shared element and becomes the button that takes the picture. The auto-capture countdown closes
 * around it in saffron. Under reduce motion there is no ring animation and the shutter still fires when the window
 * ends.
 */
@Composable
private fun ShutterButton(state: CameraUiState, readyToCapture: () -> Boolean, onClick: () -> Unit) {
    val countdown = rememberAutoCaptureProgress(
        // Only where a window is waited out: continuous and hands-free take the page without one.
        active = state.countsDown && readyToCapture(),
        key = state.pageCount,
        autoCaptureMillis = state.autoCaptureMillis,
    )
    val label = stringResource(R.string.os_feature_camera_impl_capture)
    Box(contentAlignment = Alignment.Center) {
        AutoCaptureRing(progress = countdown, size = SHUTTER_RING)
        // A shot being taken and written, a press waiting for it, or the session being finished (DT2-015): the orb dims and a ring
        // turns round it, so a press in that moment is seen to be held (one is queued) rather than lost without a sign.
        val busy = state.capturing || state.busy || state.shotQueued
        val busyLabel = stringResource(R.string.os_feature_camera_impl_state_busy)
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(SHUTTER_RING - 8.dp),
                color = CameraChrome.ink,
                strokeWidth = 3.dp,
            )
        }
        OrbShutter(
            onClick = onClick,
            contentDescription = label,
            size = SHUTTER_ORB,
            busy = busy,
            ringColor = CameraChrome.ink,
            modifier = Modifier
                .osSharedElement(SharedKeys.SCAN_ORB)
                .alpha(if (busy) SHUTTER_BUSY_ALPHA else 1f)
                .semantics { if (busy) stateDescription = busyLabel },
        )
    }
}

@Composable
private fun DoneButton(onClick: () -> Unit) {
    // The board's Done: a camera-chrome pill, the word and a chevron. It only leaves capture for the Review, so it stays Done.
    Row(
        Modifier
            .height(48.dp)
            .cameraChrome(RoundedCornerShape(percent = 50))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 20.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.os_feature_camera_impl_finish),
            color = CameraChrome.ink,
            style = MaterialTheme.typography.labelLarge,
        )
        Icon(OsIcons.ChevronRight, contentDescription = null, tint = CameraChrome.ink, modifier = Modifier.size(18.dp))
    }
}

/**
 * The stack of captured pages, as the board's tray: the last page as a small paper stack and a cream badge with the
 * count at its corner. A tap opens the tray.
 */
@Composable
private fun PageStack(
    pages: List<CapturedPage>,
    thumbnail: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** True while the last page is still being finished behind the shutter (R01a-003). */
    working: Boolean = false,
) {
    if (pages.isEmpty()) {
        Spacer(modifier.size(width = STACK_WIDTH, height = STACK_HEIGHT))
        return
    }
    val label = pluralStringResource(R.plurals.os_feature_camera_impl_page_counter, pages.size, pages.size)
    Box(
        modifier
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(top = 10.dp, end = 10.dp),
    ) {
        PaperStack(
            pageCount = pages.size,
            modifier = Modifier.size(width = STACK_WIDTH, height = STACK_HEIGHT),
        ) {
            PageThumbnail(path = thumbnail, contentDescription = null, modifier = Modifier.matchParentSize())
            if (working) WorkingMark(Modifier.align(Alignment.BottomEnd))
        }
        Text(
            text = pages.size.toString(),
            color = CameraChrome.onInk,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(x = 10.dp, y = (-10).dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(CameraChrome.ink)
                .wrapContentSize(Alignment.Center),
        )
    }
}

/** The page tray: thumbnails with reorder, retake and delete, and a retake offer where the check found a problem. */
@Composable
private fun PageTray(
    pages: List<CapturedPage>,
    thumbnails: Map<PageId, String>,
    focusedPageId: PageId?,
    quality: Map<PageId, Int>,
    onAction: (CameraAction) -> Unit,
    unsettled: Set<PageId> = emptySet(),
    problems: Map<PageId, String> = emptyMap(),
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
    ) {
        // Indexed: looking each page's place up with indexOf made a long tray quadratic on every recomposition.
        itemsIndexed(items = pages, key = { _, page -> page.id.value }) { index, page ->
            val problem = problems[page.id]
            TrayThumbnail(
                page = page,
                thumbnail = trayPicture(page, thumbnails),
                index = index,
                total = pages.size,
                focused = page.id == focusedPageId,
                needsRetake = (quality[page.id] ?: 0) != 0 || problem != null,
                onAction = onAction,
                working = page.id in unsettled,
                problem = problem,
            )
        }
    }
}

@Composable
private fun TrayThumbnail(
    page: CapturedPage,
    thumbnail: String?,
    index: Int,
    total: Int,
    focused: Boolean,
    needsRetake: Boolean,
    onAction: (CameraAction) -> Unit,
    /** True while the page is still being finished behind the shutter (R01a-003): a quiet mark, never a gate. */
    working: Boolean = false,
    /** What went wrong while the page was being finished, as a [pageProblemText] key; null when nothing did. */
    problem: String? = null,
) {
    val label = stringResource(R.string.os_feature_camera_impl_cd_tray_thumbnail, index + 1)
    val workingLabel = stringResource(R.string.os_feature_camera_impl_page_working)
    val problemText = problem?.let { pageProblemText(it) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(width = 64.dp, height = 84.dp)
                .clip(RoundedCornerShape(OsTheme.shape.thumbnail))
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) CameraChrome.ink else OsTheme.colors.rim,
                    shape = RoundedCornerShape(OsTheme.shape.thumbnail),
                )
                .clickable(role = Role.Button) {
                    onAction(CameraAction.FocusPage(if (focused) null else page.id))
                }
                .semantics {
                    contentDescription = label
                    when {
                        problemText != null -> stateDescription = problemText
                        working -> stateDescription = workingLabel
                    }
                },
        ) {
            // The page lifts from here onto the Review stack (R.11): the Review draws it under the same key.
            PageThumbnail(
                path = thumbnail,
                contentDescription = null,
                modifier = Modifier.matchParentSize().osSharedElement(reviewPageSharedKey(page.id.value)),
            )
            if (working) WorkingMark(Modifier.align(Alignment.BottomEnd))
        }
        if (problemText != null) {
            Text(
                text = problemText,
                color = OsTheme.colors.onGlass,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 4,
                modifier = Modifier.width(PROBLEM_TEXT_WIDTH).padding(top = 4.dp),
            )
        }
        if (needsRetake) {
            // A suggestion, never a gate: one tap retakes in place, the cross says the page is fine as it is.
            Row(verticalAlignment = Alignment.CenterVertically) {
                OsChip(
                    text = stringResource(R.string.os_feature_camera_impl_retake_prompt),
                    onClick = { onAction(CameraAction.RetakePage(page.id)) },
                    selected = true,
                )
                OsIconButton(
                    icon = OsIcons.Close,
                    contentDescription = stringResource(R.string.os_feature_camera_impl_keep_page),
                    onClick = { onAction(CameraAction.DismissQuality(page.id)) },
                    size = 48.dp,
                    tint = OsTheme.colors.onGlass,
                )
            }
        }
        // A page the quality check flagged is still a page: its move and delete buttons are offered beside the prompt.
        if (focused) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OsIconButton(
                    icon = OsIcons.Back,
                    contentDescription = stringResource(R.string.os_feature_camera_impl_move_left),
                    onClick = { onAction(CameraAction.MovePage(page.id, -1)) },
                    enabled = index > 0,
                    size = 48.dp,
                    tint = OsTheme.colors.onGlass,
                )
                OsIconButton(
                    icon = OsIcons.Camera,
                    contentDescription = stringResource(R.string.os_feature_camera_impl_retake_page),
                    onClick = { onAction(CameraAction.RetakePage(page.id)) },
                    size = 48.dp,
                    tint = OsTheme.colors.onGlass,
                )
                OsIconButton(
                    icon = OsIcons.Delete,
                    contentDescription = stringResource(R.string.os_feature_camera_impl_delete_page),
                    onClick = { onAction(CameraAction.DeletePage(page.id)) },
                    size = 48.dp,
                    tint = OsTheme.colors.onGlass,
                )
                OsIconButton(
                    icon = OsIcons.ChevronRight,
                    contentDescription = stringResource(R.string.os_feature_camera_impl_move_right),
                    onClick = { onAction(CameraAction.MovePage(page.id, 1)) },
                    enabled = index < total - 1,
                    size = 48.dp,
                    tint = OsTheme.colors.onGlass,
                )
            }
        }
    }
}

/**
 * The picture the tray shows for a page: its thumbnail once the quality check has made it, and until then its original, which the
 * image loader decodes small for the size it is drawn at. A page kept at the shutter is in the tray at once (R01a-003), so it has a
 * picture from the moment it is taken rather than a blank sheet until its outline is settled.
 */
internal fun trayPicture(page: CapturedPage, thumbnails: Map<PageId, String>): String? =
    thumbnails[page.id] ?: page.originalPath.takeIf { it.isNotEmpty() }

/** The quiet mark on a page still being finished behind the shutter: a small ring in the corner, under the page's own label. */
@Composable
private fun WorkingMark(modifier: Modifier = Modifier) {
    Box(
        modifier
            .padding(4.dp)
            .size(18.dp)
            .clip(CircleShape)
            .background(CameraChrome.ink.copy(alpha = WORKING_MARK_ALPHA)),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(12.dp),
            color = CameraChrome.onInk,
            strokeWidth = 2.dp,
        )
    }
}

/** What the tray says about a page that could not be finished behind the shutter. */
@Composable
private fun pageProblemText(key: String): String = when (key) {
    PAGE_UNREADABLE -> stringResource(R.string.os_feature_camera_impl_page_unreadable)
    PAGE_NOT_SAVED -> stringResource(R.string.os_feature_camera_impl_page_not_saved)
    else -> stringResource(R.string.os_feature_camera_impl_page_not_finished)
}

private const val WORKING_MARK_ALPHA = 0.72f
private const val SHUTTER_BUSY_ALPHA = 0.55f
private val PROBLEM_TEXT_WIDTH = 112.dp

private val SHEET_RADIUS = 28.dp

/** The trailing panel's width in a landscape window: the shutter row, the page stack and the More control fit in it. */
private val SIDE_PANEL_WIDTH = 344.dp
/** The orb inside the shutter's ring; with the ring it is the artboard's 72dp shutter plus a little. */
private val SHUTTER_ORB = 58.dp
private val SHUTTER_RING = 88.dp
private val STACK_WIDTH = 48.dp
private val STACK_HEIGHT = 62.dp

/**
 * The title of a capture mode (FR-CAP-013..).
 *
 * A mode names itself by key (`CaptureModeInfo.titleKey`), and a key is not a resource: the modes live in `capture`
 * modules that cannot see this module's strings. The core modes are mapped here; a mode this build has not heard
 * of falls back to its own id, readable if not polished, rather than showing nothing.
 */
@Composable
internal fun modeTitle(modeId: String): String = when (modeId) {
    "document" -> stringResource(R.string.os_feature_camera_impl_mode_document)
    "idcard" -> stringResource(R.string.os_feature_camera_impl_mode_idcard)
    "receipt" -> stringResource(R.string.os_feature_camera_impl_mode_receipt)
    "whiteboard" -> stringResource(R.string.os_feature_camera_impl_mode_whiteboard)
    "book" -> stringResource(R.string.os_feature_camera_impl_mode_book)
    "book_rtl" -> stringResource(R.string.os_feature_camera_impl_mode_book_rtl)
    "businesscard" -> stringResource(R.string.os_feature_camera_impl_mode_businesscard)
    "passport" -> stringResource(R.string.os_feature_camera_impl_mode_passport)
    "barcode" -> stringResource(R.string.os_feature_camera_impl_mode_barcode)
    "textgrab" -> stringResource(R.string.os_feature_camera_impl_mode_textgrab)
    "photo" -> stringResource(R.string.os_feature_camera_impl_mode_photo)
    "idphoto" -> stringResource(R.string.os_feature_camera_impl_mode_idphoto)
    "long" -> stringResource(R.string.os_feature_camera_impl_mode_long)
    "table" -> stringResource(R.string.os_feature_camera_impl_mode_table)
    "evidence" -> stringResource(R.string.os_feature_camera_impl_mode_evidence)
    else -> modeId
}

/** The short line under a mode's title in More modes, or null for a mode this build does not describe. */
@Composable
internal fun modeLine(modeId: String): String? = when (modeId) {
    "receipt" -> stringResource(R.string.os_feature_camera_impl_line_receipt)
    "idcard" -> stringResource(R.string.os_feature_camera_impl_line_idcard)
    "document" -> stringResource(R.string.os_feature_camera_impl_line_document)
    "book" -> stringResource(R.string.os_feature_camera_impl_line_book)
    "barcode" -> stringResource(R.string.os_feature_camera_impl_line_barcode)
    "whiteboard" -> stringResource(R.string.os_feature_camera_impl_line_whiteboard)
    "book_rtl" -> stringResource(R.string.os_feature_camera_impl_line_book_rtl)
    "long" -> stringResource(R.string.os_feature_camera_impl_line_long)
    "table" -> stringResource(R.string.os_feature_camera_impl_line_table)
    "passport" -> stringResource(R.string.os_feature_camera_impl_line_passport)
    "businesscard" -> stringResource(R.string.os_feature_camera_impl_line_businesscard)
    "idphoto" -> stringResource(R.string.os_feature_camera_impl_line_idphoto)
    "textgrab" -> stringResource(R.string.os_feature_camera_impl_line_textgrab)
    "evidence" -> stringResource(R.string.os_feature_camera_impl_line_evidence)
    "photo" -> stringResource(R.string.os_feature_camera_impl_line_photo)
    else -> null
}
