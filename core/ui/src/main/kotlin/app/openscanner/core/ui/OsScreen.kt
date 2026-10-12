// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme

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
    content: @Composable (Modifier) -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() },
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (trailing != null) trailing()
        }
        content(Modifier.fillMaxWidth())
    }
}

/** A section wrapper inside a screen: header plus its rows. */
@Composable
fun OsSettingsSectionFrame(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    content: @Composable () -> Unit,
) {
    Column(modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(
            text = title.uppercase(),
            color = OsTheme.colors.inkFaint,
            style = app.openscanner.core.designsystem.theme.AppType.sectionHeader,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
            )
        }
        // A Column, not a Box: sections pass their rows straight in, and a Box drew them all on top of each other.
        Column(Modifier.fillMaxWidth()) { content() }
    }
}
