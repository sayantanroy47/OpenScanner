// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.motion.AutoCaptureRing
import app.openscanner.core.designsystem.motion.rememberAutoCaptureProgress
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.CapturedPage
import app.openscanner.core.model.PageId
import app.openscanner.core.ui.PageThumbnail

/**
 * The camera's controls, laid out as the Camera artboard draws them (M1 1.4-17).
 *
 * Top: close, the auto-capture state, the torch. Bottom: a frosted sheet carrying the mode, the page stack, the
 * shutter and Done. Everything that the artboard does not draw - grid, level, lens, shutter sound - sits in one
 * small row of chips in that sheet, so the viewfinder itself stays clear. The camera is always frosted glass
 * (ARD 6): over a live preview a blur is both the most expensive and the least legible choice.
 */
@Composable
internal fun CameraTopBar(
    state: CameraUiState,
    glass: GlassState,
    onAction: (CameraAction) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        GlassSurface(state = glass, shape = CircleShape, tierOverride = GlassTier.FROSTED) {
            OsIconButton(
                icon = Icons.Filled.Close,
                contentDescription = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_close),
                onClick = onClose,
                tint = OsTheme.colors.onGlass,
            )
        }
        Spacer(Modifier.weight(1f))
        GlassSurface(state = glass, shape = RoundedCornerShape(percent = 50), tierOverride = GlassTier.FROSTED) {
            Text(
                text = stringResource(
                    if (state.autoCapture) {
                        R.string.os_feature_camera_impl_auto_on
                    } else {
                        R.string.os_feature_camera_impl_auto_off
                    },
                ),
                color = OsTheme.colors.onGlass,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .clickable(role = Role.Switch) { onAction(CameraAction.ToggleAutoCapture) }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
            )
        }
        Spacer(Modifier.weight(1f))
        GlassSurface(state = glass, shape = CircleShape, tierOverride = GlassTier.FROSTED) {
            OsIconButton(
                icon = CameraIcons.Bolt,
                contentDescription = stringResource(R.string.os_feature_camera_impl_torch),
                onClick = { onAction(CameraAction.ToggleTorch) },
                selected = state.session?.torchOn == true,
                tint = if (state.session?.torchOn == true) OsTheme.colors.accent else OsTheme.colors.onGlass,
            )
        }
    }
}

/** The frosted sheet at the bottom of the viewfinder. */
@Composable
internal fun CameraBottomSheet(
    state: CameraUiState,
    glass: GlassState,
    modeTitle: String,
    thumbnails: Map<PageId, String>,
    onAction: (CameraAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    var trayOpen by remember { mutableStateOf(false) }
    val pages = state.session?.pages.orEmpty()
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = SHEET_RADIUS, topEnd = SHEET_RADIUS),
        tierOverride = GlassTier.FROSTED,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                text = modeTitle,
                color = OsTheme.colors.onGlass,
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(Modifier.height(6.dp))
            SecondaryControls(state, onAction)
            if (trayOpen && pages.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                PageTray(
                    pages = pages,
                    thumbnails = thumbnails,
                    focusedPageId = state.focusedPageId,
                    quality = state.quality,
                    onAction = onAction,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    PageStack(
                        pages = pages,
                        thumbnail = pages.lastOrNull()?.let { thumbnails[it.id] },
                        open = trayOpen,
                        onClick = { trayOpen = !trayOpen },
                    )
                }
                ShutterButton(state = state, onClick = { onAction(CameraAction.Shutter) })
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

@Composable
private fun SecondaryControls(state: CameraUiState, onAction: (CameraAction) -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.lenses.size > 1) {
            OsChip(
                text = stringResource(R.string.os_feature_camera_impl_lens),
                onClick = { onAction(CameraAction.NextLens) },
            )
        }
        OsChip(
            text = stringResource(R.string.os_feature_camera_impl_grid),
            onClick = { onAction(CameraAction.ToggleGrid) },
            selected = state.session?.gridVisible == true,
        )
        OsChip(
            text = stringResource(R.string.os_feature_camera_impl_level),
            onClick = { onAction(CameraAction.ToggleLevel) },
            selected = state.session?.levelVisible == true,
        )
        if (state.canFinish) {
            OsChip(
                text = stringResource(R.string.os_feature_camera_impl_discard),
                onClick = { onAction(CameraAction.Discard) },
            )
        }
        OsChip(
            text = stringResource(R.string.os_feature_camera_impl_shutter_sound),
            onClick = { onAction(CameraAction.ToggleShutterSound) },
            selected = state.session?.shutterSoundEnabled == true,
        )
    }
}

/**
 * The shutter: a white ring around a white disc, as the artboard draws it, with the auto-capture countdown closing
 * around it. Under reduce motion there is no ring and the shutter still fires when the window ends.
 */
@Composable
private fun ShutterButton(state: CameraUiState, onClick: () -> Unit) {
    val countdown = rememberAutoCaptureProgress(
        active = state.autoCapture && state.guidance.readyToCapture,
        key = state.pageCount,
        autoCaptureMillis = state.autoCaptureMillis,
    )
    val label = stringResource(R.string.os_feature_camera_impl_capture)
    Box(contentAlignment = Alignment.Center) {
        AutoCaptureRing(progress = countdown, size = SHUTTER_RING)
        Box(
            Modifier
                .size(SHUTTER_OUTER)
                .border(BorderStroke(3.dp, OsTheme.colors.onGlass), CircleShape)
                .padding(5.dp)
                .clip(CircleShape)
                .background(OsTheme.colors.onGlass.copy(alpha = if (state.capturing) BUSY_ALPHA else 1f))
                .clickable(role = Role.Button, onClickLabel = label) { onClick() }
                .semantics { contentDescription = label },
        )
    }
}

@Composable
private fun DoneButton(onClick: () -> Unit) {
    Text(
        text = stringResource(R.string.os_feature_camera_impl_finish),
        color = OsTheme.colors.onGlass,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier
            .clip(RoundedCornerShape(percent = 50))
            .border(BorderStroke(1.dp, OsTheme.colors.rim), RoundedCornerShape(percent = 50))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 14.dp),
    )
}

/** The stack of captured pages: the last page, a count, and a tap that opens the tray. */
@Composable
private fun PageStack(pages: List<CapturedPage>, thumbnail: String?, open: Boolean, onClick: () -> Unit) {
    if (pages.isEmpty()) {
        Spacer(Modifier.size(width = STACK_WIDTH, height = STACK_HEIGHT))
        return
    }
    val label = pluralStringResource(R.plurals.os_feature_camera_impl_page_counter, pages.size, pages.size)
    Box(
        Modifier
            .size(width = STACK_WIDTH, height = STACK_HEIGHT)
            .clip(RoundedCornerShape(OsTheme.shape.thumbnail))
            .border(
                width = if (open) 2.dp else 1.dp,
                color = if (open) OsTheme.colors.onGlass else OsTheme.colors.rim,
                shape = RoundedCornerShape(OsTheme.shape.thumbnail),
            )
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
    ) {
        PageThumbnail(path = thumbnail, contentDescription = null, modifier = Modifier.matchParentSize())
        Text(
            text = pages.size.toString(),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(3.dp)
                .clip(CircleShape)
                .background(OsTheme.colors.paper)
                .padding(horizontal = 6.dp, vertical = 1.dp),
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
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
    ) {
        items(items = pages, key = { it.id.value }) { page ->
            TrayThumbnail(
                page = page,
                thumbnail = thumbnails[page.id],
                index = pages.indexOf(page),
                total = pages.size,
                focused = page.id == focusedPageId,
                needsRetake = (quality[page.id] ?: 0) != 0,
                onAction = onAction,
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
) {
    val label = stringResource(R.string.os_feature_camera_impl_cd_tray_thumbnail, index + 1)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(width = 64.dp, height = 84.dp)
                .clip(RoundedCornerShape(OsTheme.shape.thumbnail))
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) OsTheme.colors.accent else OsTheme.colors.rim,
                    shape = RoundedCornerShape(OsTheme.shape.thumbnail),
                )
                .clickable(role = Role.Button) {
                    onAction(CameraAction.FocusPage(if (focused) null else page.id))
                }
                .semantics { contentDescription = label },
        ) {
            PageThumbnail(path = thumbnail, contentDescription = null, modifier = Modifier.matchParentSize())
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
                    icon = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.os_feature_camera_impl_keep_page),
                    onClick = { onAction(CameraAction.DismissQuality(page.id)) },
                    size = 32.dp,
                    tint = OsTheme.colors.onGlass,
                )
            }
        } else if (focused) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OsIconButton(
                    icon = Icons.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.os_feature_camera_impl_move_left),
                    onClick = { onAction(CameraAction.MovePage(page.id, -1)) },
                    enabled = index > 0,
                    size = 32.dp,
                    tint = OsTheme.colors.onGlass,
                )
                OsIconButton(
                    icon = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.os_feature_camera_impl_retake_page),
                    onClick = { onAction(CameraAction.RetakePage(page.id)) },
                    size = 32.dp,
                    tint = OsTheme.colors.onGlass,
                )
                OsIconButton(
                    icon = Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.os_feature_camera_impl_delete_page),
                    onClick = { onAction(CameraAction.DeletePage(page.id)) },
                    size = 32.dp,
                    tint = OsTheme.colors.onGlass,
                )
                OsIconButton(
                    icon = Icons.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.os_feature_camera_impl_move_right),
                    onClick = { onAction(CameraAction.MovePage(page.id, 1)) },
                    enabled = index < total - 1,
                    size = 32.dp,
                    tint = OsTheme.colors.onGlass,
                )
            }
        }
    }
}

private val SHEET_RADIUS = 28.dp
private val SHUTTER_OUTER = 72.dp
private val SHUTTER_RING = 88.dp
private val STACK_WIDTH = 48.dp
private val STACK_HEIGHT = 62.dp
private const val BUSY_ALPHA = 0.6f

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
    "id_card" -> stringResource(R.string.os_feature_camera_impl_mode_idcard)
    "receipt" -> stringResource(R.string.os_feature_camera_impl_mode_receipt)
    "whiteboard" -> stringResource(R.string.os_feature_camera_impl_mode_whiteboard)
    "book", "book_rtl" -> stringResource(R.string.os_feature_camera_impl_mode_book)
    "barcode" -> stringResource(R.string.os_feature_camera_impl_mode_barcode)
    else -> modeId
}
