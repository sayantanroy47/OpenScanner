// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.layout.listEndClearance
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.NetworkSlice
import app.openscanner.core.ui.OsBackButton
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection

/**
 * Search across every setting (Milestone R, R.13, pick S2): a field, then the rows and pages it matches, each with the path it sits on
 * ("Privacy and security › App lock"). Tapping a result opens its room with the row lit ([onOpen]). A word the app names differently
 * gets one line: "OpenScanner calls these a PIN or a passphrase."
 */
@Composable
fun SettingsSearchScreen(
    sections: List<SettingsSection>,
    networkSlices: List<NetworkSlice>,
    initialQuery: String,
    onBack: () -> Unit,
    onOpen: (SettingsSearchItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    val items = settingsSearchItems(sections, networkSlices)
    val results = remember(query, items) { SettingsSearch.search(query, items) }
    val synonyms = remember(query) { SettingsSearch.synonymsUsed(query) }
    val scroll = rememberScrollState()
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 18.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsBackButton(onClick = onBack)
        }
        OsTextField(
            value = query,
            onValueChange = { query = it },
            label = stringResource(R.string.os_feature_settings_impl_search_hint),
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        when {
            query.isBlank() -> {
                Text(
                    text = stringResource(R.string.os_feature_settings_impl_search_try),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            results.isEmpty() -> {
                Text(
                    text = stringResource(R.string.os_feature_settings_impl_search_none, query.trim()),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            else -> {
                if ("password" in synonyms) {
                    Text(
                        text = stringResource(
                            R.string.os_feature_settings_impl_search_synonym,
                            stringResource(R.string.os_feature_settings_impl_synonym_pin),
                        ),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
                results.forEach { result ->
                    OsListRow(
                        title = result.item.title,
                        subtitle = result.item.pathTitles.joinToString(" › "),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onOpen(result.item) },
                    )
                }
            }
        }
        // Room to scroll the last result clear of the floating dock, and of the navigation bar beneath it (LocalDockClearance).
        // With the keyboard up the spacer grows to its height, so the last field or result can scroll above it (N1).
        Spacer(Modifier.navigationBarsPadding().imePadding().height(listEndClearance()))
    }
}

/**
 * Every place search can land, in the order the rooms show them: each section's page, then each of its rows. A row's path names its
 * room, its section and, when it has one, its sub-page.
 */
@Composable
internal fun settingsSearchItems(
    sections: List<SettingsSection>,
    networkSlices: List<NetworkSlice>,
): List<SettingsSearchItem> {
    val items = ArrayList<SettingsSearchItem>()
    sections.sortedBy { it.order }.forEach { section ->
        val roomTitle = stringResource(section.group.titleRes())
        val sectionTitle = section.title()
        items += SettingsSearchItem(
            group = section.group,
            sectionId = section.id,
            entryId = null,
            title = sectionTitle,
            pathTitles = listOf(roomTitle),
            keywords = section.searchKeywords,
        )
        section.entries().forEach { entry ->
            items += SettingsSearchItem(
                group = section.group,
                sectionId = section.id,
                entryId = entry.id,
                title = entry.title,
                pathTitles = listOfNotNull(roomTitle, sectionTitle, entry.subPage),
                keywords = entry.keywords,
                page = if (entry.advanced) SettingsSearchPage.ADVANCED else SettingsSearchPage.ROOM,
            )
        }
    }
    // The Network page (R.13b): its slices' rows, found by name and opened on that page.
    val networkTitle = stringResource(R.string.os_feature_settings_impl_network_title)
    val privacyTitle = stringResource(SettingsGroup.PRIVACY.titleRes())
    networkSlices.sortedBy { it.order }.forEach { slice ->
        val sliceTitle = slice.title()
        slice.entries().forEach { entry ->
            items += SettingsSearchItem(
                group = SettingsGroup.PRIVACY,
                sectionId = SEARCH_NETWORK_SECTION,
                entryId = entry.id,
                title = entry.title,
                pathTitles = listOf(privacyTitle, networkTitle, sliceTitle),
                keywords = entry.keywords,
                page = SettingsSearchPage.NETWORK,
            )
        }
    }
    return items
}

/** The section id a Network-page search item carries (it belongs to no section). */
internal const val SEARCH_NETWORK_SECTION: String = "network"
