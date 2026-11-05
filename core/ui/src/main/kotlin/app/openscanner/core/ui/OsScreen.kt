// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.LocalInSettingsFrame
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.component.PaperCutIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.layout.LocalDockClearance
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular

/**
 * The shared screen frame: a large title, an optional trailing action and the scrolling body.
 *
 * Every feature screen uses it, so the app's headers stay identical without each feature
 * reimplementing them (ADR-0014: features talk through core UI only).
 *
 * ## v2: back on the start side (Milestone R, phase R.1)
 *
 * The redesign's header rule is **a back arrow on the start side for every pushed screen, and an X only on sheets and
 * dialogs**. A screen passes [onBack] and the frame draws that arrow before the title (it mirrors in right-to-left
 * layouts), announced as "Back". Screens that still put a close or back button in [trailing] keep working; later
 * phases move them onto [onBack].
 */
@Composable
fun OsScreen(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    /**
     * The title's size. Detail screens keep the board's 28px document title; the two top-level screens
     * (Library, Settings) pass `displaySmall`, the board's 36px.
     */
    titleStyle: TextStyle = MaterialTheme.typography.headlineMedium,
    /**
     * Keeps the body clear of the navigation bar. The app draws edge to edge and gives screens no insets, so without it a
     * screen's last control (Merge, Save, Run) sat under the system's back and home buttons. A screen that pads its own
     * bottom (a sheet over a picture, a pinned action bar) passes false.
     */
    padNavigationBar: Boolean = true,
    /** Draws the back arrow on the start side and calls this when it is tapped (OsScreen v2, see above). */
    onBack: (() -> Unit)? = null,
    content: @Composable (Modifier) -> Unit,
) {
    val dockClearance = LocalDockClearance.current
    // The keyboard lifts the body too (N1): the app draws edge to edge, so the window no longer shrinks for it, and a field or a Save
    // near the foot of a form was typed into blind. The keyboard padding consumes the navigation bar it covers, so it never adds twice.
    Column(
        modifier = modifier.fillMaxWidth().then(if (padNavigationBar) Modifier.navigationBarsPadding().imePadding() else Modifier),
    ) {
        PushedHeader(
            title = title,
            onBack = onBack,
            titleStyle = titleStyle,
            titleLines = 1,
            subtitle = subtitle,
            subtitleStyle = MaterialTheme.typography.bodyMedium.tabular(),
            trailing = trailing,
        )
        // The body stops short of the dock where one floats over the screen, so its last row is never under the bar.
        content(Modifier.fillMaxWidth().padding(bottom = dockClearance))
    }
}

/**
 * The one header of every pushed screen (A13-011): the back arrow on the start side, the title, an optional line under it,
 * and the trailing actions on the title's line. [OsScreen] and [OsWorkbenchHeader] both draw it, so they differ only in size:
 * [titleStyle] and [titleLines] (one line that steps down to fit, or up to two lines that end in an ellipsis).
 */
@Composable
internal fun PushedHeader(
    title: String,
    onBack: (() -> Unit)?,
    titleStyle: TextStyle,
    titleLines: Int,
    subtitle: String?,
    subtitleStyle: TextStyle,
    trailing: (@Composable () -> Unit)?,
    trailingRow: (@Composable RowScope.() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = if (onBack != null) 6.dp else 22.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
        // Back and the actions sit on the title's line, not in the middle of a title and a two-line subtitle (critique
        // 2026-10-26: Trash and Automations drew the arrow halfway down their explanation).
        verticalAlignment = Alignment.Top,
    ) {
        if (onBack != null) {
            OsBackButton(onClick = onBack)
            Spacer(Modifier.width(4.dp))
        }
        Column(Modifier.weight(1f)) {
            if (titleLines == 1) {
                // A line that steps down to fit, and wraps onto a second line rather than cutting a word at 200 % text ("Open-source
                // licences" was cut to "Open-source li..."). A one-word title that is too wide for one line still steps down first.
                BasicText(
                    text = title,
                    style = titleStyle.copy(color = OsTheme.colors.ink),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = titleStyle.fontSize, stepSize = 1.sp),
                    modifier = Modifier.semantics { heading() },
                )
            } else {
                Text(
                    text = title,
                    color = OsTheme.colors.ink,
                    style = titleStyle,
                    maxLines = titleLines,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    color = OsTheme.colors.inkFaint,
                    style = subtitleStyle,
                    maxLines = if (titleLines == 1) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        if (trailing != null) trailing()
        if (trailingRow != null) Row(verticalAlignment = Alignment.CenterVertically, content = trailingRow)
    }
}

/**
 * The one back control of a pushed screen: the Fold back arrow (mirrored right to left) as a 48 dp icon button,
 * announced as "Back". [OsScreen], [OsWorkbench] and [AdvancedScreen] draw it; a screen with its own header uses it
 * so every back reads the same.
 */
@Composable
fun OsBackButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    OsIconButton(
        icon = OsIcons.Back,
        contentDescription = stringResource(R.string.os_core_ui_action_back),
        onClick = onClick,
        modifier = modifier,
    )
}

/**
 * A settings group as the board draws it: a sentence-case heading in faint ink, then the rows on one card with a
 * hairline border and 20dp corners. Rows separate themselves with [app.openscanner.core.designsystem.component.OsDivider].
 *
 * ## The frame insets the content (A13b-040, the root fix for the D2 "text on the card border" faults)
 *
 * The card insets everything in it 16 dp on each side. That covers the rows, the dividers and every free child (a bare `Text`,
 * a field, a chip row), so none of them can sit on the card's border. The rows drop their own horizontal inset inside a card
 * ([app.openscanner.core.designsystem.component.LocalInSettingsFrame]), so the inset is applied once. A child of a card must not
 * add its own horizontal inset: only vertical padding.
 */
@Composable
fun OsSettingsSectionFrame(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    /** A small paper-cut picture beside the heading (idea board 04); a section's sub-groups leave it out. */
    art: PaperCutArt? = null,
    content: @Composable () -> Unit,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
        Row(
            Modifier.padding(start = 4.dp, end = 4.dp, top = 22.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (art != null) {
                PaperCutIcon(art, size = 34.dp)
                Spacer(Modifier.width(10.dp))
            }
            Text(
                text = title,
                color = if (art != null) OsTheme.colors.ink else OsTheme.colors.inkFaint,
                style = if (art != null) MaterialTheme.typography.titleMedium else AppType.sectionHeader,
                modifier = Modifier.semantics { heading() },
            )
        }
        if (subtitle != null) {
            Text(
                text = subtitle,
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
            )
        }
        val shape = RoundedCornerShape(OsTheme.shape.row)
        // A Column, not a Box: sections pass their rows straight in, and a Box drew them all on top of each other.
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(OsTheme.colors.card)
                .border(1.dp, OsTheme.colors.outline, shape),
        ) {
            CompositionLocalProvider(LocalInSettingsFrame provides true) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { content() }
            }
        }
    }
}
