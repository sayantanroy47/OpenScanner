// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular

/**
 * Wide titles that collapse (idea board 15).
 *
 * A top-level screen opens with its title big, in Mona Sans's widest cut, as the first thing in its list, so it
 * scrolls away with the content. As it goes, [OsCollapsedTitleBar] fades in over the top: a glass bar with the title at
 * reading size, so the screen never loses its name.
 */
@Composable
fun OsLargeTitle(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(top = 14.dp, bottom = 6.dp),
    ) {
        // The actions sit beside the title; the line under it has the whole width, so it does not wrap early.
        val hero = OsTheme.type.hero
        val measurer = rememberTextMeasurer()
        // How wide the title is at its smallest step: narrower than that beside the actions and they go on a line of their own.
        val smallest = remember(title, hero, measurer) {
            measurer.measure(title, hero.copy(fontSize = TITLE_MIN_SIZE), maxLines = 1).size.width
        }
        val gap = with(LocalDensity.current) { ACTIONS_GAP.roundToPx() }
        Layout(
            content = {
                // One line that shrinks to fit (large text, a long name, two chips beside it) rather than cutting the
                // screen's own name short.
                BasicText(
                    text = title,
                    style = hero.copy(color = OsTheme.colors.ink),
                    maxLines = 1,
                    autoSize = TextAutoSize.StepBased(minFontSize = TITLE_MIN_SIZE, maxFontSize = hero.fontSize, stepSize = 1.sp),
                    modifier = Modifier.semantics { heading() },
                )
                if (trailing != null) Box { trailing() }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { measurables, constraints ->
            val width = constraints.maxWidth
            val actions = measurables.getOrNull(1)?.measure(constraints.copy(minWidth = 0, minHeight = 0))
            val beside = actions == null || width - actions.width >= smallest
            val text = measurables[0].measure(
                Constraints(maxWidth = if (beside) width - (actions?.width ?: 0) else width),
            )
            if (beside) {
                // A narrow pane (a list beside its detail, a phone on its side with three chips) left too little room, and the
                // smallest step was still cut ("Librar"); below this width the actions move under the title instead.
                val height = maxOf(text.height, actions?.height ?: 0)
                layout(width, height) {
                    text.place(0, (height - text.height) / 2)
                    actions?.place(width - actions.width, (height - actions.height) / 2)
                }
            } else {
                val actionsHeight = actions?.height ?: 0
                layout(width, text.height + gap + actionsHeight) {
                    text.place(0, 0)
                    actions?.place(0, text.height + gap)
                }
            }
        }
        if (subtitle != null) {
            Text(
                text = subtitle,
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodyMedium.tabular(),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/**
 * The glass bar the title collapses into. [collapse] runs 0 (the big title is in view, the bar is hidden) to 1 (the
 * title has scrolled away); the bar fades and settles in over that range.
 */
@Composable
fun OsCollapsedTitleBar(
    title: String,
    collapse: () -> Float,
    glassState: GlassState,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    GlassSurface(
        state = glassState,
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                val c = collapse()
                alpha = c
                translationY = -(1f - c) * 10.dp.toPx()
            },
        shape = RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(52.dp)
                .padding(start = 22.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (trailing != null) trailing()
        }
    }
}

/** How far the first item (the big title) has scrolled away, 0 to 1, for a grid. */
@Composable
fun LazyGridState.titleCollapse(): State<Float> {
    val distance = with(LocalDensity.current) { COLLAPSE_DISTANCE.dp.toPx() }
    return remember(this, distance) {
        derivedStateOf {
            if (firstVisibleItemIndex > 0) 1f else (firstVisibleItemScrollOffset / distance).coerceIn(0f, 1f)
        }
    }
}

/** The same for a list. */
@Composable
fun LazyListState.titleCollapse(): State<Float> {
    val distance = with(LocalDensity.current) { COLLAPSE_DISTANCE.dp.toPx() }
    return remember(this, distance) {
        derivedStateOf {
            if (firstVisibleItemIndex > 0) 1f else (firstVisibleItemScrollOffset / distance).coerceIn(0f, 1f)
        }
    }
}

/** The same for a plain scrolling column. */
@Composable
fun ScrollState.titleCollapse(): State<Float> {
    val distance = with(LocalDensity.current) { COLLAPSE_DISTANCE.dp.toPx() }
    return remember(this, distance) { derivedStateOf { (value / distance).coerceIn(0f, 1f) } }
}

/**
 * A group heading with its count at the far end, in tabular figures: "Today 3", "This week 7", "September 12".
 */
@Composable
fun OsGroupHeading(text: String, count: Int, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 2.dp)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = text, color = OsTheme.colors.ink, style = OsTheme.type.group, modifier = Modifier.weight(1f))
        Text(
            text = count.toString(),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.labelMedium.tabular(),
        )
    }
}

/** How far the big title scrolls before the bar is fully in. */
private const val COLLAPSE_DISTANCE = 72f

/** The smallest step the large title shrinks to before its actions move under it. */
private val TITLE_MIN_SIZE = 22.sp

/** The space between the title and its actions when they sit under it. */
private val ACTIONS_GAP = 8.dp
