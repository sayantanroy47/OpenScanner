// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.osPageOf
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular

/*
 * The live-preview helpers a workbench page uses: the before/after split (Compress, filters, clean-up) and the
 * page-of-N pager under the page.
 */

/**
 * Before and after on one page, split by a handle the person drags (X2): [before] shows on the start side of the
 * split, [after] on the end side, both filling the page. Tags name each side, with an optional figure ("Before ·
 * 4.2 MB", "After · 1.1 MB"). The tool feeds the two renders; both are drawn at the page's full size, so the split
 * compares the same spot.
 *
 * The split is adjustable with TalkBack too: it is a slider ("Compare before and after") that swipes in steps.
 *
 * @param split where the handle sits, 0 (all after) to 1 (all before), and [onSplitChange] moves it. See
 *   [rememberSplit] for a saved default at the middle.
 */
@Composable
fun OsBeforeAfter(
    before: @Composable () -> Unit,
    after: @Composable () -> Unit,
    split: Float,
    onSplitChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    beforeFigure: String? = null,
    afterFigure: String? = null,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val change by rememberUpdatedState(onSplitChange)
    val current by rememberUpdatedState(split.coerceIn(0f, 1f))
    val description = stringResource(R.string.os_core_ui_preview_compare)
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .pointerInput(rtl) {
                // The drag is measured from where it started, not from the split as the last composition saw it: touch events
                // can arrive several times a frame, and each one would otherwise start from the same stale value and lose the others.
                var startValue = 0f
                var travelled = 0f
                detectHorizontalDragGestures(
                    onDragStart = {
                        startValue = current
                        travelled = 0f
                    },
                ) { pointer, dx ->
                    pointer.consume()
                    val width = size.width.toFloat().coerceAtLeast(1f)
                    travelled += if (rtl) -dx else dx
                    change((startValue + travelled / width).coerceIn(0f, 1f))
                }
            }
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(current, 0f..1f, steps = SPLIT_STEPS)
                setProgress { target ->
                    change(target.coerceIn(0f, 1f))
                    true
                }
            },
    ) {
        val widthPx = constraints.maxWidth.toFloat()
        val s = current
        Box(Modifier.fillMaxSize()) { after() }
        // The before render, clipped to the start side of the split. In right-to-left the start side is the right.
        Box(
            Modifier
                .fillMaxSize()
                .drawWithContent {
                    val edge = if (rtl) size.width * (1f - s) else size.width * s
                    if (rtl) {
                        clipRect(left = edge) { this@drawWithContent.drawContent() }
                    } else {
                        clipRect(right = edge) { this@drawWithContent.drawContent() }
                    }
                },
        ) { before() }
        // The split line and its knob. Placed with an offset from the start edge, which the layout mirrors in RTL.
        val handleX = with(LocalDensity.current) { (widthPx * s).toDp() }
        Box(
            Modifier
                .fillMaxHeight()
                .width(2.dp)
                .offset(x = handleX - 1.dp)
                .background(OsTheme.colors.ink)
                .clearAndSetSemantics { },
        )
        Row(
            Modifier
                .align(Alignment.CenterStart)
                .offset(x = handleX - KNOB_SIZE / 2)
                .size(KNOB_SIZE)
                .shadow(6.dp, CircleShape)
                .clip(CircleShape)
                .background(OsTheme.colors.paper)
                .clearAndSetSemantics { },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            OsIcon(OsIcons.NudgeLeft, contentDescription = null, tint = OsTheme.colors.ink, modifier = Modifier.size(14.dp))
            OsIcon(OsIcons.NudgeRight, contentDescription = null, tint = OsTheme.colors.ink, modifier = Modifier.size(14.dp))
        }
        SplitTag(
            text = if (beforeFigure != null) {
                stringResource(R.string.os_core_ui_preview_before_with, beforeFigure)
            } else {
                stringResource(R.string.os_core_ui_preview_before)
            },
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(OsSpacing.xs),
        )
        SplitTag(
            text = if (afterFigure != null) {
                stringResource(R.string.os_core_ui_preview_after_with, afterFigure)
            } else {
                stringResource(R.string.os_core_ui_preview_after)
            },
            // On a narrow page (a tall page drawn small) the two tags do not fit side by side: "After" lay on top of "Before"
            // and hid it. There it moves to the bottom corner on its own side.
            modifier = Modifier
                .align(if (maxWidth < SPLIT_TAGS_SIDE_BY_SIDE) Alignment.BottomEnd else Alignment.TopEnd)
                .padding(OsSpacing.xs),
        )
    }
}

/** Below this width the Before and After tags cannot share the top edge of the page. */
private val SPLIT_TAGS_SIDE_BY_SIDE = 280.dp

/** The same split for two painters (bitmaps a tool rendered), each drawn to fill the page. */
@Composable
fun OsBeforeAfter(
    before: Painter,
    after: Painter,
    split: Float,
    onSplitChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    beforeFigure: String? = null,
    afterFigure: String? = null,
) {
    OsBeforeAfter(
        before = { Image(before, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) },
        after = { Image(after, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) },
        split = split,
        onSplitChange = onSplitChange,
        modifier = modifier,
        beforeFigure = beforeFigure,
        afterFigure = afterFigure,
    )
}

/** A split position that survives rotation, starting in the middle. Use with [OsBeforeAfter]. */
@Composable
fun rememberSplit(initial: Float = 0.5f): SplitHolder {
    var value by rememberSaveable { mutableFloatStateOf(initial) }
    return SplitHolder(value) { value = it }
}

/** A split value and the way to move it, from [rememberSplit]. */
data class SplitHolder(val value: Float, val onChange: (Float) -> Unit)

/**
 * "‹ Page 3 of 12 ›" under the page: previous and next as 48 dp buttons (mirrored right to left) around the count in
 * tabular figures. A one-page document draws the count alone.
 *
 * @param page the 1-based page shown; [onPageChange] gets the new 1-based page.
 */
@Composable
fun OsPagePager(
    page: Int,
    pageCount: Int,
    onPageChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        if (pageCount > 1) {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_core_ui_page_previous),
                onClick = { onPageChange((page - 1).coerceAtLeast(1)) },
                enabled = page > 1,
            )
        }
        Text(
            text = osPageOf(page, pageCount),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.labelMedium.tabular(),
            modifier = Modifier.padding(horizontal = OsSpacing.xs),
        )
        if (pageCount > 1) {
            OsIconButton(
                icon = OsIcons.ChevronRight,
                contentDescription = stringResource(R.string.os_core_ui_page_next),
                onClick = { onPageChange((page + 1).coerceAtMost(pageCount)) },
                enabled = page < pageCount,
            )
        }
    }
}

/** A small tag on the page naming a side of the split, on a paper pill so it reads over any render. */
@Composable
private fun SplitTag(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = OsTheme.colors.ink,
        style = MaterialTheme.typography.labelSmall.tabular(),
        modifier = modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(OsTheme.colors.paper.copy(alpha = TAG_PAPER_ALPHA))
            .padding(horizontal = 9.dp, vertical = 4.dp)
            .clearAndSetSemantics { },
    )
}

private val KNOB_SIZE = 34.dp

/** TalkBack moves the split in tenths. */
private const val SPLIT_STEPS = 9

private const val TAG_PAPER_ALPHA = 0.9f
