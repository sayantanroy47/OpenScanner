// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular

/**
 * The design system's display components: empty state, page-stack thumbnail, status badge,
 * switch row, segmented control and divider.
 *
 * The empty state below is the one the library, search and trash all use (FR-LIB-001). The rest are
 * here for the same reason it is: a piece of layout several screens share, which none of them should
 * have to re-invent.
 */
@Composable
fun OsEmptyState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    action: (@Composable () -> Unit)? = null,
    /** A drawn scene in place of [icon] (idea board 06); the library, search and trash each have one. */
    scene: EmptyScene? = null,
    /** A paper-cut picture in place of [icon] (idea board 04), for an empty state without a scene of its own. */
    art: PaperCutArt? = null,
) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (scene != null) {
            EmptySceneArt(scene)
            Spacer(Modifier.height(18.dp))
        } else if (art != null) {
            PaperCutIcon(art, size = 104.dp, float = true)
            Spacer(Modifier.height(18.dp))
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = OsTheme.colors.inkFaint,
                modifier = Modifier.size(40.dp),
            )
            Spacer(Modifier.height(16.dp))
        }
        // A picture above gets the wide heading; either way the lines are balanced, so a two-line heading never
        // leaves one word on its own.
        val headline = if (scene != null || art != null) {
            MaterialTheme.typography.titleLarge
        } else {
            MaterialTheme.typography.titleMedium
        }
        Text(
            title,
            color = OsTheme.colors.ink,
            style = headline.copy(lineBreak = LineBreak.Heading),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = message,
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
        if (action != null) {
            Spacer(Modifier.height(20.dp))
            action()
        }
    }
}

/**
 * The page-stack thumbnail the library shows for a document: up to three sheets fanned out, with
 * the first page drawn on top when its image is available (FR-LIB-001).
 *
 * ## The fan spreads on press (M1 task 1.2-06)
 *
 * The sheets are real, so the press animation moves *them* rather than drawing an overlay — the earlier
 * `Modifier.fanOnPress` in `motion/` painted translucent rectangles, which over real sheets would have been a
 * second, disagreeing fan. That piece exists for a caller with no sheets of its own; here the geometry is
 * already correct and only the spread changes.
 *
 * The spread is driven by [interaction], which the row hoists so the fan and the row's press scale read the
 * **same** press. Two sources would be two answers to "is this held", which shows up as a stack that opens
 * while the row does not move.
 *
 * Under reduce motion the spread is constant at the resting fan, because a press that animated would be
 * motion — and the stack's *count* is information that stays visible either way.
 *
 * @param content the first page's image; the stack renders without it while the image loads.
 */
@Composable
fun PageStackThumbnail(
    pageCount: Int,
    modifier: Modifier = Modifier,
    width: Dp = 76.dp,
    height: Dp = 96.dp,
    interaction: InteractionSource? = null,
    content: (@Composable () -> Unit)? = null,
) {
    PaperStack(
        pageCount = pageCount,
        modifier = modifier.padding(top = 8.dp, end = 8.dp).size(width, height),
        interaction = interaction,
        content = content,
    )
}

/**
 * A document as the board draws it (`thumb()` in `gen.js`): the first page on top, and for longer documents one or
 * two sheets showing behind it, each nudged up and right and tilted (1.5 and 3 degrees), the furthest a little
 * faded. It fills whatever size [modifier] gives it, so the library's 186dp cards and a 38dp resume thumbnail are the
 * same component.
 *
 * ## Living stacks (idea board 12)
 *
 * - [tilt] gives each stack its own slight lean, so a library reads as paper set down by hand rather than a grid of
 *   tiles. Callers seed it from the document's id, so a stack keeps its lean between visits.
 * - Held (through [interaction]), the sheets fan apart to either side, the back one left and the middle one right,
 *   and the top page lifts, so you can see there is more inside before opening it.
 * - [count] adds the page count as a small ink tab on the corner.
 *
 * Under reduce motion the stack stays at rest; the number of sheets is information and is always shown.
 *
 * @param coverModifier goes on the top page only; the library uses it to hand the cover to the document screen.
 */
@Composable
fun PaperStack(
    pageCount: Int,
    modifier: Modifier = Modifier,
    interaction: InteractionSource? = null,
    tilt: Float = 0f,
    count: Int? = null,
    coverModifier: Modifier = Modifier,
    content: (@Composable () -> Unit)? = null,
) {
    val motion = OsTheme.motion
    val pressed = interaction?.collectIsPressedAsState()?.value ?: false
    val spread by animateFloatAsState(
        targetValue = if (pressed && motion.animationsEnabled) 1f else 0f,
        animationSpec = motion.expressive,
        label = "paperStackSpread",
    )
    val dark = OsTheme.spec.dark
    val sheet = if (dark) Color(0xFFEDEBE6) else Color(0xFFEAE6DE)
    val shadow = if (dark) Color.Black.copy(alpha = 0.5f) else Color(0xFF3C2D14).copy(alpha = 0.32f)
    val shape = RoundedCornerShape(3.dp)
    Box(modifier.graphicsLayer { rotationZ = tilt }) {
        if (pageCount > 2) {
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        // At rest up and to the right of the top page; held, it swings out to the left.
                        translationX = (8f - 30f * spread).dp.toPx()
                        translationY = -(8f + 2f * spread).dp.toPx()
                        rotationZ = 3f - 14f * spread
                        alpha = 0.8f + 0.2f * spread
                    }
                    .shadow(8.dp, shape, ambientColor = shadow, spotColor = shadow)
                    .background(sheet, shape),
            )
        }
        if (pageCount > 1) {
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        translationX = (4f + 18f * spread).dp.toPx()
                        translationY = -(4f + 3f * spread).dp.toPx()
                        rotationZ = 1.5f + 9f * spread
                    }
                    .shadow(8.dp, shape, ambientColor = shadow, spotColor = shadow)
                    .background(sheet, shape),
            )
        }
        Box(
            Modifier
                .matchParentSize()
                .then(coverModifier)
                .graphicsLayer {
                    translationY = -(8f * spread).dp.toPx()
                    rotationZ = -1.5f * spread
                }
                .shadow((10f + 8f * spread).dp, shape, ambientColor = shadow, spotColor = shadow)
                .clip(shape)
                .background(Color.White),
        ) {
            CompositionLocalProvider(LocalOnWhitePaper provides true) { content?.invoke() }
        }
        if (count != null && count > 1) {
            Text(
                text = count.toString(),
                color = OsTheme.colors.paper,
                style = MaterialTheme.typography.labelSmall.tabular(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 6.dp, y = 6.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(OsTheme.colors.ink)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
    }
}

/** A stack's lean, in degrees, seeded from [key] so it never changes for the same document: within ±1.4 degrees. */
fun stackTilt(key: String): Float {
    val bucket = (key.hashCode() and 0x7fffffff) % TILT_STEPS
    return (bucket - TILT_STEPS / 2) * 0.35f
}

private const val TILT_STEPS = 9

/**
 * True inside a [PaperStack]'s page: what is drawn there sits on white paper, so a placeholder should let the white
 * show rather than paint the theme's paper colour (near-black in dark mode) over it.
 */
val LocalOnWhitePaper = staticCompositionLocalOf { false }

/** The per-document status badge (FR-LIB-008). */
@Composable
fun StatusBadge(
    text: String,
    modifier: Modifier = Modifier,
    tone: BadgeTone = BadgeTone.NEUTRAL,
) {
    val color = when (tone) {
        BadgeTone.NEUTRAL -> OsTheme.colors.inkMuted
        BadgeTone.ACTIVE -> OsTheme.colors.accent
        BadgeTone.SUCCESS -> OsTheme.colors.success
        BadgeTone.ERROR -> OsTheme.colors.error
    }
    Text(
        text = text,
        color = color,
        style = MaterialTheme.typography.labelSmall,
        modifier = modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

enum class BadgeTone { NEUTRAL, ACTIVE, SUCCESS, ERROR }

/** A settings row with a switch; the whole row is the target, not just the switch (FR-UX-009). */
@Composable
fun OsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    OsListRow(
        title = title,
        subtitle = subtitle,
        modifier = modifier.fillMaxWidth(),
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
                colors = SwitchDefaults.colors(
                    // The board's switch: a white knob on both sides, saffron track when on, a hairline track when off.
                    checkedThumbColor = Color.White,
                    checkedTrackColor = OsTheme.colors.accent,
                    checkedBorderColor = Color.Transparent,
                    uncheckedThumbColor = Color.White,
                    uncheckedTrackColor = OsTheme.colors.outline,
                    uncheckedBorderColor = Color.Transparent,
                ),
            )
        },
        onClick = { onCheckedChange(!checked) },
    )
}

/** A segmented control; Settings uses it for the theme and glass choices (FR-UX-018). */
@Composable
fun <T> OsSegmentedControl(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
) {
    Row(
        // The board's segmented control: a field-coloured track, and the chosen option lifted onto a paper pill.
        // Ink on paper, not saffron: choosing a theme is not the screen's primary action.
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(OsTheme.colors.field)
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            Box(
                modifier = Modifier
                    .weight(1f, fill = true)
                    .then(
                        if (isSelected) {
                            Modifier
                                .shadow(1.dp, RoundedCornerShape(11.dp))
                                .clip(RoundedCornerShape(11.dp))
                                .background(OsTheme.colors.paper)
                        } else {
                            Modifier.clip(RoundedCornerShape(11.dp))
                        },
                    )
                    .clickable(enabled = !isSelected) { onSelect(option) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label(option),
                    color = if (isSelected) OsTheme.colors.ink else OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

/** A hairline in the theme's outline colour. */
@Composable
fun OsDivider(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(OsTheme.colors.outline),
    )
}
