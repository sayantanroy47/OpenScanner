// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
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
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingsSection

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

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_settings_impl_about_title)

    @Composable
    override fun Content(modifier: Modifier) {
        val context = LocalContext.current
        val version = rememberVersionName(context)

        // The board's rows carry no icons; a chevron marks the ones that go somewhere.
        OsSettingsSectionFrame(title = title(), modifier = modifier) {
            OsListRow(
                title = stringResource(R.string.os_feature_settings_impl_version_title),
                trailing = { Text(version, style = MaterialTheme.typography.bodyMedium) },
            )
            OsDivider()
            OsListRow(
                title = stringResource(R.string.os_feature_settings_impl_source_title),
                subtitle = stringResource(R.string.os_feature_settings_impl_source_subtitle),
                trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
                onClick = { openSourceLink(context) },
            )
            OsDivider()
            OsListRow(
                title = stringResource(R.string.os_feature_settings_impl_licenses_title),
                subtitle = stringResource(R.string.os_feature_settings_impl_licenses_subtitle),
                trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
                onClick = onOpenLicenses,
            )
            OsDivider()
            OsListRow(
                title = stringResource(R.string.os_feature_settings_impl_diagnostics_title),
                subtitle = stringResource(R.string.os_feature_settings_impl_diagnostics_row),
                trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
                onClick = onOpenDiagnostics,
            )
        }
    }
}

@Composable
private fun rememberVersionName(context: android.content.Context): String =
    androidx.compose.runtime.remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0.0"
        }.getOrDefault("1.0.0")
    }

private fun openSourceLink(context: android.content.Context) {
    runCatching {
        context.startActivity(
            android.content.Intent(
                android.content.Intent.ACTION_VIEW,
                SOURCE_URL.toUri(),
            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** The repository the About section links to; the string row shows the same address. */
private const val SOURCE_URL = "https://github.com/sayantanroy47/OpenScanner"
