// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.motion.processingShimmer
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme

/*
 * The states kit's skeletons (P1): placeholders in the **real shape of the content**, so nothing jumps when the real
 * thing arrives. Only the content waits: a screen's title, search and chips are real from the first frame.
 *
 * Each shape is the board's `.skel`: a soft field wash with a slow sweep of light, the sweep off under reduce motion
 * (a loop is the one motion a motion-sensitive person cannot look away from; the shapes alone say "loading"). They
 * carry no semantics of their own: wrap them in [OsLoadingGate], which shows them after 300 ms and announces one
 * label for the whole skeleton.
 */

/**
 * The skeleton fill on any shape: the field wash and the sweep. For a placeholder none of the shapes below covers.
 */
@Composable
fun Modifier.osSkeleton(shape: Shape = RoundedCornerShape(SKELETON_CORNER)): Modifier = this
    .clearAndSetSemantics { }
    .clip(shape)
    .background(OsTheme.colors.field)
    .processingShimmer()

/**
 * A line of text that has not arrived: [widthFraction] of the available width, [height] tall (12 dp is body text,
 * 10 dp a caption).
 */
@Composable
fun OsSkeletonLine(
    modifier: Modifier = Modifier,
    widthFraction: Float = 1f,
    height: Dp = 12.dp,
) {
    Box(
        modifier
            .fillMaxWidth(widthFraction.coerceIn(0.05f, 1f))
            .height(height)
            .osSkeleton(RoundedCornerShape(percent = 50)),
    )
}

/**
 * A paragraph that has not arrived, [lines] long: full lines with a shorter last one, the way text ends. The widths
 * are fixed (no randomness), so the skeleton is the same on every frame and in every screenshot.
 */
@Composable
fun OsSkeletonText(lines: Int, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(OsSpacing.xs)) {
        repeat(lines.coerceAtLeast(1)) { index ->
            val last = index == lines - 1
            OsSkeletonLine(widthFraction = if (last) LAST_LINE_FRACTION else LINE_FRACTIONS[index % LINE_FRACTIONS.size])
        }
    }
}

/**
 * A document that has not arrived, as the Library draws one: a page stack (two leaning sheets at the page's
 * 100 : 130 proportion, with the same [tilt] the real card will have) and a title line under it. Pass the real card's
 * seeded tilt (`stackTilt(id)`) when the id is known, so the real stack lands exactly where its skeleton was.
 *
 * @param caption false leaves out the title line, for a stack shown alone.
 */
@Composable
fun OsSkeletonPageStack(
    modifier: Modifier = Modifier,
    tilt: Float = 0f,
    caption: Boolean = true,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(OsSpacing.xs)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(PAGE_ASPECT)
                .graphicsLayer { rotationZ = tilt },
        ) {
            // The sheet behind, nudged up and turned a little, as a real stack's second page is.
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        translationX = 4.dp.toPx()
                        translationY = -4.dp.toPx()
                        rotationZ = 1.5f
                    }
                    .osSkeleton(RoundedCornerShape(OsTheme.shape.page)),
            )
            Box(
                Modifier
                    .matchParentSize()
                    .osSkeleton(RoundedCornerShape(OsTheme.shape.page)),
            )
        }
        if (caption) OsSkeletonLine(widthFraction = 0.72f, height = 10.dp)
    }
}

/**
 * A list row that has not arrived: an optional [leading] thumbnail (a 40 × 52 dp page), a title line and a shorter
 * meta line, at the height of an `OsListRow`.
 */
@Composable
fun OsSkeletonRow(modifier: Modifier = Modifier, leading: Boolean = true) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = OsSpacing.md, vertical = OsSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OsSpacing.sm),
    ) {
        if (leading) {
            Box(
                Modifier
                    .size(width = 40.dp, height = 52.dp)
                    .osSkeleton(RoundedCornerShape(OsTheme.shape.page)),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(OsSpacing.xs)) {
            OsSkeletonLine(widthFraction = 0.66f, height = 13.dp)
            OsSkeletonLine(widthFraction = 0.4f, height = 10.dp)
        }
    }
}

/** A chip that has not arrived (a filter whose count is still being read): the chip's pill at [width]. */
@Composable
fun OsSkeletonChip(modifier: Modifier = Modifier, width: Dp = 72.dp) {
    Box(
        modifier
            .padding(vertical = OsSpacing.xxs)
            .size(width = width, height = 40.dp)
            .osSkeleton(RoundedCornerShape(percent = 50)),
    )
}

private val SKELETON_CORNER = 8.dp

/** A page's width to height (the board's thumbnails are 100 : 130). */
private const val PAGE_ASPECT = 100f / 130f

/** Full-ish lines vary a little so a paragraph does not read as a grid. */
private val LINE_FRACTIONS = floatArrayOf(1f, 0.94f, 0.97f, 0.9f)

private const val LAST_LINE_FRACTION = 0.62f
