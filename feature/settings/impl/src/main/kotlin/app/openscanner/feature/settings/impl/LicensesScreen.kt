// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.common.OsResult
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsScreen

/**
 * The open-source licence list (NFR-LEGAL-001).
 *
 * The app is AGPL-3.0-or-later and ships other people's work, so this screen is not a courtesy: it is the
 * notice the licences require. It lists every dependency in the FOSS build with the licence it declares.
 *
 * **The screen takes its list as a parameter** rather than reading the bundle itself. That keeps the screen
 * a pure function of its data — which is what lets it have screenshot baselines in all 18 theme variants,
 * with no asset loading involved — and leaves the reading to [LicenseRepository].
 *
 * A dependency whose licence is a URL rather than an SPDX identifier is shown with the name licensee
 * reported, not hidden. OpenCV is the current example, and a reader seeing "Apache-2.0" as a link has more
 * information than one seeing a blank cell.
 */
@Composable
fun LicensesScreen(
    licenses: List<LicenseEntry>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    /** True when the bundle could not be read: a failure to report, not an empty list. The screen offers to try again. */
    failed: Boolean = false,
    onRetry: () -> Unit = {},
) {
    OsScreen(
        title = stringResource(R.string.os_feature_settings_impl_licenses_screen_title),
        modifier = modifier,
        onBack = onBack,
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            when {
                loading -> {
                    // Nothing yet: rendering an empty state during the read would flash "No notices" for
                    // one frame, which reads as a failure rather than as waiting.
                }

                failed -> {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_settings_impl_licenses_unreadable_title),
                        message = stringResource(R.string.os_feature_settings_impl_licenses_unreadable_message),
                        action = {
                            OsSecondaryButton(
                                text = stringResource(R.string.os_feature_settings_impl_licenses_unreadable_retry),
                                onClick = onRetry,
                            )
                        },
                    )
                }

                licenses.isEmpty() -> {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_settings_impl_licenses_empty_title),
                        message = stringResource(R.string.os_feature_settings_impl_licenses_empty_message),
                    )
                }

                else -> {
                    LazyColumn(Modifier.fillMaxSize()) {
                        // Scrolls with the list: held above it, at large text it took a third of the screen.
                        item {
                            Text(
                                text = stringResource(
                                    R.string.os_feature_settings_impl_licenses_intro,
                                    sourceAddressShown(stringResource(R.string.os_feature_settings_impl_source_url)),
                                ),
                                color = OsTheme.colors.inkMuted,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                            )
                        }
                        items(licenses, key = { it.coordinate }) { entry ->
                            LicenseRow(entry)
                            OsDivider()
                        }
                    }
                }
            }
        }
    }
}

/** One dependency: what it is, and the licence it declares. */
@Composable
private fun LicenseRow(entry: LicenseEntry) {
    Column(
        Modifier
            .fillMaxWidth()
            // One focus stop per dependency: TalkBack reads its name, version and licence together, not as three separate lines.
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(
            text = entry.displayName,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            // The coordinate, so a reader can find the artefact. The version belongs here rather than in
            // the title because the title is the POM's human name and often already contains it.
            text = entry.coordinate,
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodySmall,
        )
        entry.licenses.forEach { license ->
            Text(
                text = license.label,
                // Faint ink, not saffron: one licence among a hundred rows is not the screen's primary action.
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/**
 * The screen wired to its data: reads the committed bundle once and renders [LicensesScreen].
 *
 * The read is a `LaunchedEffect` rather than a ViewModel because there is nothing to observe — the bundle
 * is an asset that cannot change while the app runs. A ViewModel here would add a lifecycle to manage for
 * a value that is constant, which is the kind of ceremony that makes a codebase harder to read without
 * making it more correct.
 */
@Composable
fun LicensesEntryScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val repository = remember(context) { LicenseRepository(context) }
    // The result is kept whole: a failed read is reported as a failure, not shown as an empty list ("No notices").
    var result by remember { mutableStateOf<OsResult<List<LicenseEntry>>?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(repository, attempt) {
        result = null
        result = repository.load()
    }

    val licenses = result?.getOrNull()
    LicensesScreen(
        licenses = licenses.orEmpty(),
        onBack = onBack,
        modifier = modifier,
        loading = result == null,
        failed = result != null && licenses == null,
        onRetry = { attempt++ },
    )
}
