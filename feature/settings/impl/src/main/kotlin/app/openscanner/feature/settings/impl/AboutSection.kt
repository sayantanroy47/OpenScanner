// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.settingsRowHighlight

/**
 * Settings -> About (NFR-LEGAL-001).
 *
 * It shows the version, the source-code link and the third-party notices. **The notices row opens the
 * licences screen (1.1-16)**; before that screen existed it opened the repository's licence file, which was
 * the same content by a longer route and, for a user reading the app, no route at all.
 *
 * [onOpenLicenses] is a callback rather than an `AppNavigator` so this section keeps depending on nothing
 * but `core:ui` and the design system — the shell decides where the row goes, which is the same shape the
 * other sections use for `onConsentChange`.
 */
class AboutSection(
    private val onOpenLicenses: () -> Unit = {},
    private val onOpenDiagnostics: () -> Unit = {},
) : SettingsSection {
    override val id: String = "about"
    override val order: Int = 900
    override val searchKeywords: List<String> =
        listOf("about", "version", "licence", "license", "source", "notices")

    /** The Look and about room (R.13): the look, and About at its foot. */
    override val group: SettingsGroup = SettingsGroup.LOOK

    @Composable
    override fun entries(): List<SettingEntry> = listOf(
        SettingEntry(
            id = "about.version",
            title = stringResource(R.string.os_feature_settings_impl_version_title),
            kind = SettingKind.LINK,
            keywords = listOf("version", "build", "release", "update"),
        ),
        SettingEntry(
            id = "about.source",
            title = stringResource(R.string.os_feature_settings_impl_source_title),
            kind = SettingKind.LINK,
            keywords = listOf("source", "code", "github", "open source"),
        ),
        SettingEntry(
            id = "about.licences",
            title = stringResource(R.string.os_feature_settings_impl_licenses_title),
            kind = SettingKind.LINK,
            keywords = listOf("licence", "license", "notices", "legal"),
        ),
        SettingEntry(
            id = "about.diagnostics",
            title = stringResource(R.string.os_feature_settings_impl_diagnostics_title),
            kind = SettingKind.LINK,
            keywords = listOf("diagnostics", "log", "versions", "models", "share", "report", "crash"),
        ),
    )

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_settings_impl_about_title)

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        val context = LocalContext.current
        val undoHost = LocalUndoHost.current
        val version = rememberVersionName(context)
        // The build's own source address (A11c-020): the repository, or the release page the build names.
        val sourceUrl = stringResource(R.string.os_feature_settings_impl_source_url)
        val openFailed = stringResource(R.string.os_feature_settings_impl_source_open_failed)

        // The board's rows carry no icons; a chevron marks the ones that go somewhere.
        OsSettingsSectionFrame(title = title(), modifier = modifier, art = PaperCutArt.ABOUT) {
            OsListRow(
                title = stringResource(R.string.os_feature_settings_impl_version_title),
                trailing = { Text(version, style = MaterialTheme.typography.bodyMedium) },
                modifier = Modifier.settingsRowHighlight("about.version", highlightEntryId),
            )
            OsDivider()
            OsListRow(
                title = stringResource(R.string.os_feature_settings_impl_source_title),
                subtitle = sourceAddressShown(sourceUrl),
                trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
                // A phone with no app for a web address says so, rather than the tap doing nothing.
                onClick = { if (!openSourceLink(context, sourceUrl)) undoHost?.show(openFailed) },
                modifier = Modifier.settingsRowHighlight("about.source", highlightEntryId),
            )
            OsDivider()
            OsListRow(
                title = stringResource(R.string.os_feature_settings_impl_licenses_title),
                subtitle = stringResource(R.string.os_feature_settings_impl_licenses_subtitle),
                trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
                onClick = onOpenLicenses,
                modifier = Modifier.settingsRowHighlight("about.licences", highlightEntryId),
            )
            OsDivider()
            OsListRow(
                title = stringResource(R.string.os_feature_settings_impl_diagnostics_title),
                subtitle = stringResource(R.string.os_feature_settings_impl_diagnostics_row),
                trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
                onClick = onOpenDiagnostics,
                modifier = Modifier.settingsRowHighlight("about.diagnostics", highlightEntryId),
            )
        }
    }
}

/** The installed version name. A dash when the system will not say, rather than a version the app did not check. */
@Composable
private fun rememberVersionName(context: android.content.Context): String =
    androidx.compose.runtime.remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: UNKNOWN_VERSION
        }.getOrDefault(UNKNOWN_VERSION)
    }

private const val UNKNOWN_VERSION = "—"

/** Opens [url] in the app that handles web addresses. False when none does, so the screen can say so. */
private fun openSourceLink(context: android.content.Context, url: String): Boolean = runCatching {
    context.startActivity(
        android.content.Intent(
            android.content.Intent.ACTION_VIEW,
            url.toUri(),
        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
    )
    true
}.getOrDefault(false)
