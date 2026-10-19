// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.CrashReportRoute
import app.openscanner.core.navigation.DiagnosticsRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LicensesRoute
import app.openscanner.core.navigation.SettingsRoute
import app.openscanner.core.navigation.SettingsSectionRoute
import app.openscanner.core.navigation.StorageRoute
import app.openscanner.core.navigation.detailPaneMetadata
import app.openscanner.core.navigation.listPaneMetadata
import app.openscanner.core.navigation.openDetail
import app.openscanner.core.ui.SettingsSection
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The settings destinations (ADR-0014).
 *
 * The shell passes the collected sections in, so this installer knows the screens and nothing else.
 *
 * **The licences screen is registered here (1.1-16)**, beside the About section that links to it: a route
 * belongs with the screen that answers it, and the shell keeps only destinations no feature owns.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class SettingsEntries(
    private val sections: List<SettingsSection>,
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 200

    override fun EntryProviderScope<NavKey>.install() {
        // The list pane on a wide window, and the whole page on a phone (FR-UX-008). The open section is the one on top
        // of the stack, when it is a section, so its row stays marked while its detail is on screen.
        entry<SettingsRoute>(metadata = listPaneMetadata()) {
            SettingsScreen(
                sections = sections,
                selectedSectionId = (navigator.current as? SettingsSectionRoute)?.sectionId,
                onOpenSection = { sectionId -> navigator.openDetail(SettingsSectionRoute(sectionId)) },
            )
        }
        entry<SettingsSectionRoute>(metadata = detailPaneMetadata()) { route ->
            SettingsSectionDetail(
                section = sections.firstOrNull { it.id == route.sectionId },
                onBack = { navigator.back() },
            )
        }
        entry<LicensesRoute> {
            LicensesEntryScreen(onBack = { navigator.back() })
        }
        entry<DiagnosticsRoute> {
            DiagnosticsScreen(
                onBack = { navigator.back() },
                onOpenCrashReport = { navigator.goTo(CrashReportRoute) },
            )
        }
        entry<CrashReportRoute> {
            CrashReportScreen(onBack = { navigator.back() })
        }
        entry<StorageRoute> {
            StorageScreen(onBack = { navigator.back() })
        }
    }
}
