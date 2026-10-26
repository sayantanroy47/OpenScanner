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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.component.PaperCutIcon
import app.openscanner.core.designsystem.icon.OsIcons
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
    Column(modifier = modifier.fillMaxWidth().then(if (padNavigationBar) Modifier.navigationBarsPadding() else Modifier)) {
        Row(
            Modifier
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
                // One line that steps down to fit: a long one-word title ("Automations" at 200 % text) never breaks mid-word.
                BasicText(
                    text = title,
                    style = titleStyle.copy(color = OsTheme.colors.ink),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = titleStyle.fontSize, stepSize = 1.sp),
                    modifier = Modifier.semantics { heading() },
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            if (trailing != null) trailing()
        }
        content(Modifier.fillMaxWidth())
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
        val shape = RoundedCornerShape(20.dp)
        // A Column, not a Box: sections pass their rows straight in, and a Box drew them all on top of each other.
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(OsTheme.colors.card)
                .border(1.dp, OsTheme.colors.outline, shape),
        ) { content() }
    }
}
