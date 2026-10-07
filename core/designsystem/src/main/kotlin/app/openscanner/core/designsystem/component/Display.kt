// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme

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
) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = OsTheme.colors.inkFaint,
                modifier = Modifier.size(40.dp),
            )
            Spacer(Modifier.height(16.dp))
        }
        Text(title, color = OsTheme.colors.ink, style = MaterialTheme.typography.titleMedium)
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
 * @param content the first page's image; the stack renders without it while the image loads.
 */
@Composable
fun PageStackThumbnail(
    pageCount: Int,
    modifier: Modifier = Modifier,
    width: Dp = 76.dp,
    height: Dp = 96.dp,
    content: (@Composable () -> Unit)? = null,
) {
    val sheets = pageCount.coerceIn(1, 3)
    Box(modifier = modifier.size(width = width + 12.dp, height = height + 8.dp)) {
        // Back sheets first, so the front one paints last.
        for (index in sheets - 1 downTo 0) {
            val depth = index
            Box(
                Modifier
                    .padding(start = (depth * 5).dp, top = (depth * 3).dp)
                    .size(width, height)
                    .rotate(if (depth == 0) 0f else depth * 1.6f)
                    .shadow(elevation = if (depth == 0) 6.dp else 1.dp, shape = RoundedCornerShape(OsTheme.shape.page))
                    .clip(RoundedCornerShape(OsTheme.shape.page))
                    .background(if (depth == 0) OsTheme.colors.paper else OsTheme.colors.surfaceRaised),
            ) {
                if (depth == 0 && content != null) content()
            }
        }
    }
}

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
                    checkedThumbColor = OsTheme.colors.onAccent,
                    checkedTrackColor = OsTheme.colors.accent,
                    uncheckedThumbColor = OsTheme.colors.inkMuted,
                    uncheckedTrackColor = OsTheme.colors.surfaceRaised,
                    uncheckedBorderColor = OsTheme.colors.outline,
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
        modifier = modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(OsTheme.colors.surfaceRaised)
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            Box(
                modifier = Modifier
                    .weight(1f, fill = true)
                    .clip(RoundedCornerShape(percent = 50))
                    .then(if (isSelected) Modifier.background(OsTheme.colors.accent) else Modifier)
                    .clickable(enabled = !isSelected) { onSelect(option) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label(option),
                    color = if (isSelected) OsTheme.colors.onAccent else OsTheme.colors.inkMuted,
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
