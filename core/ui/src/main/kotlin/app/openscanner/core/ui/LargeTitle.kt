// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.RectangleShape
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
import app.openscanner.core.designsystem.theme.AppType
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
        // The widest word at the smallest step. The title may wrap onto a second line at large text, but no word is cut, so the
        // actions stay beside it only while that widest word still fits next to them.
        val longestWord = remember(title, hero, measurer) {
            title.split(' ', '\n').maxOfOrNull { word ->
                if (word.isEmpty()) 0 else measurer.measure(word, hero.copy(fontSize = TITLE_MIN_SIZE), maxLines = 1).size.width
            } ?: 0
        }
        val gap = with(LocalDensity.current) { ACTIONS_GAP.roundToPx() }
        Layout(
            content = {
                // The title shrinks to fit (large text, a long name, two chips beside it), and at 200 % text it wraps onto a
                // second line rather than being cut off after its first letters ("Open-source li...").
                BasicText(
                    text = title,
                    style = hero.copy(color = OsTheme.colors.ink),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    autoSize = TextAutoSize.StepBased(minFontSize = TITLE_MIN_SIZE, maxFontSize = hero.fontSize, stepSize = 1.sp),
                    modifier = Modifier.semantics { heading() },
                )
                if (trailing != null) Box { trailing() }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { measurables, constraints ->
            val width = constraints.maxWidth
            val actions = measurables.getOrNull(1)?.measure(constraints.copy(minWidth = 0, minHeight = 0))
            val beside = actions == null || width - actions.width >= longestWord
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
 * The bar the title collapses into. [collapse] runs 0 (the big title is in view, the bar is hidden) to 1 (the title
 * has scrolled away); the bar fades and settles in over that range.
 *
 * ## Solid by default (Milestone R, phase R.1)
 *
 * The first bar was clear glass, and the 2026-10 critique found rows reading through it while they scrolled under
 * the title. Since R.1 the bar is **solid**: the blur still runs underneath, but the screen's paper lies over it at
 * 88 % (the board's `.cbar`, paper at 86–90 %), and a hairline closes its lower edge instead of rounded corners. Text
 * never reads through, and the bar still feels lifted rather than painted on. [solid] false keeps the earlier clear
 * glass bar with rounded lower corners, for a screen that floats the bar over a picture.
 *
 * @param subtitle a second line under the title in tabular faint ink: the group in view and its count ("October
 *   2026 · 12", "This week · 35"). It follows the scroll, so pass a value derived from the list state.
 * @param leading the back arrow of a pushed screen (the redesign's one header rule: back on the start side).
 * @param trailing the screen's actions (Search, the menu), at the end.
 */
@Composable
fun OsCollapsedTitleBar(
    title: String,
    collapse: () -> Float,
    glassState: GlassState,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    solid: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    // Out of the tree while the big title is in view. A bar at alpha 0 still took taps and still spoke its back and action
    // buttons over the title. derivedStateOf reads the collapse only for its 0 boundary, so this recomposes once, not per frame.
    val showing by remember(collapse) { derivedStateOf { collapse() > 0f } }
    if (!showing) return
    val settle = Modifier.graphicsLayer {
        val c = collapse()
        alpha = c
        translationY = -(1f - c) * 10.dp.toPx()
    }
    if (!solid) {
        GlassSurface(
            state = glassState,
            modifier = modifier
                .fillMaxWidth()
                .then(settle),
            shape = RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp),
        ) {
            CollapsedBarRow(title = title, subtitle = subtitle, leading = leading, trailing = trailing)
        }
        return
    }
    Box(
        modifier
            .fillMaxWidth()
            .then(settle),
    ) {
        // The blur, clipped to the bar so the glass's floating shadow does not fall across the rows below it: the bar's
        // lower edge is a hairline, not a shadow.
        Box(
            Modifier
                .matchParentSize()
                .clipToBounds(),
        ) {
            GlassSurface(
                state = glassState,
                modifier = Modifier.fillMaxSize(),
                shape = RectangleShape,
                borderWidth = 0.dp,
            ) {}
        }
        // The paper over the blur: the colour the screen's paper surface paints, at 96 %.
        Box(
            Modifier
                .matchParentSize()
                .background(OsTheme.colors.background.copy(alpha = SOLID_BAR_PAPER_ALPHA)),
        )
        Column(Modifier.fillMaxWidth()) {
            CollapsedBarRow(title = title, subtitle = subtitle, leading = leading, trailing = trailing)
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(OsTheme.colors.outline),
            )
        }
    }
}

/** The bar's content: the back arrow, the title and its subtitle, and the actions. At least 52 dp, taller with text. */
@Composable
private fun CollapsedBarRow(
    title: String,
    subtitle: String?,
    leading: (@Composable () -> Unit)?,
    trailing: (@Composable () -> Unit)?,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            // A minimum rather than a fixed height: at 200 % font the title and its subtitle grow, and a fixed 52 dp cut
            // them off.
            .heightIn(min = 52.dp)
            .padding(start = if (leading != null) 6.dp else 22.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (leading != null) leading()
        Column(Modifier.weight(1f)) {
            // The collapsed title steps down before it cuts a word: at 200 % text "Look and about" read "Look and ab..." (D3-022).
            val titleStyle = MaterialTheme.typography.titleLarge
            BasicText(
                text = title,
                style = titleStyle.copy(color = OsTheme.colors.ink),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = titleStyle.fontSize, stepSize = 1.sp),
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    color = OsTheme.colors.inkFaint,
                    style = AppType.metadata.tabular(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) trailing()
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

/**
 * The same for a plain scrolling column. A page too short to scroll the full distance reaches 1 at its own end, so the collapsed bar is
 * whole there and does not stay half-faded over the big title (D5-008). A page that cannot scroll keeps the title in view (0).
 */
@Composable
fun ScrollState.titleCollapse(): State<Float> {
    val distance = with(LocalDensity.current) { COLLAPSE_DISTANCE.dp.toPx() }
    return remember(this, distance) {
        derivedStateOf {
            val reach = minOf(distance, maxValue.toFloat())
            if (reach <= 0f) 0f else (value / reach).coerceIn(0f, 1f)
        }
    }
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

/** The solid bar's paper over its blur: 96 %, so no row reads through it, at 200 % text either (D3-022). */
private const val SOLID_BAR_PAPER_ALPHA = 0.96f

/** How far the big title scrolls before the bar is fully in. */
private const val COLLAPSE_DISTANCE = 72f

/** The smallest step the large title shrinks to before its actions move under it. */
private val TITLE_MIN_SIZE = 22.sp

/** The space between the title and its actions when they sit under it. */
private val ACTIONS_GAP = 8.dp
