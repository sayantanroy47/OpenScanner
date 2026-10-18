// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.component.PaperCutIcon
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular

/**
 * The shared screen frame: a large title, an optional trailing action and the scrolling body.
 *
 * Every feature screen uses it, so the app's headers stay identical without each feature
 * reimplementing them (ADR-0014: features talk through core UI only).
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
    content: @Composable (Modifier) -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth().then(if (padNavigationBar) Modifier.navigationBarsPadding() else Modifier)) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 22.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = OsTheme.colors.ink,
                    style = titleStyle,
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
