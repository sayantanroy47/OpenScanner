package app.openscanner.feature.library.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsScreen
import dev.zacsweers.metrox.viewmodel.metroViewModel

/**
 * The library screen (FR-LIB-001, FR-LIB-005).
 *
 * v1.0's home: a search field at the top, the recent documents as page stacks, and the empty state
 * that teaches the first scan. Phase 2 fills in the document list; the frame, the search entry and
 * the empty state are the shell that Phase 1 ("Library frame") requires.
 */
@Composable
fun LibraryScreen(
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = metroViewModel<LibraryViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()

    OsScreen(
        title = stringResource(R.string.os_feature_library_impl_library_title),
        modifier = modifier,
        trailing = { TrashButton() },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            SearchField(
                onClick = onSearch,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )

            if (state.sampleCardVisible) {
                SampleFlagCard(Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            }

            if (state.isEmpty) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_library_impl_empty_title),
                        message = stringResource(R.string.os_feature_library_impl_empty_message),
                        icon = Icons.Filled.Search,
                    )
                }
            } else {
                Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                    Text(
                        text = stringResource(R.string.os_feature_library_impl_recent_header).uppercase(),
                        color = OsTheme.colors.inkFaint,
                        style = app.openscanner.core.designsystem.theme.AppType.sectionHeader,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                    Spacer(Modifier.height(140.dp))
                }
            }
        }
    }
}

/**
 * The search field that opens search (FR-LIB-007).
 *
 * It is a button rather than a text field: tapping it opens the dedicated search screen, which is
 * where the query, the grouped results and the highlights live.
 */
@Composable
private fun SearchField(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.os_feature_library_impl_search_hint)
    val description = stringResource(R.string.os_feature_library_impl_cd_search)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(OsTheme.shape.chip))
            .background(OsTheme.colors.surfaceRaised)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = null,
            tint = OsTheme.colors.inkMuted,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(text = label, color = OsTheme.colors.inkMuted, style = MaterialTheme.typography.bodyMedium)
    }
}

/** The placeholder the sample flag turns on; proves the drawer → store → UI path end to end. */
@Composable
private fun SampleFlagCard(modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(OsTheme.shape.card))
            .background(OsTheme.colors.accentSoft)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.os_feature_library_impl_sample_card_title),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = stringResource(R.string.os_feature_library_impl_sample_card_message),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** Trash entry point (FR-LIB-006); the screen itself arrives in Phase 2. */
@Composable
private fun TrashButton() {
    val label = stringResource(R.string.os_feature_library_impl_trash_action)
    OsChip(text = label, onClick = { /* Phase 2 wires the trash screen */ })
}

/** A compact "recent" header used once documents exist. */
@Composable
internal fun LibrarySectionHeader(text: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        Text(
            text = text.uppercase(),
            color = OsTheme.colors.inkFaint,
            style = app.openscanner.core.designsystem.theme.AppType.sectionHeader,
            modifier = Modifier.padding(vertical = 10.dp),
        )
        OsDivider()
    }
}
