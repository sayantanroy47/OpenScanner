// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.runtime.LaunchedEffect
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.CrashReportRoute
import app.openscanner.core.navigation.DiagnosticsRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LicensesRoute
import app.openscanner.core.navigation.SettingsAdvancedRoute
import app.openscanner.core.navigation.SettingsGroupRoute
import app.openscanner.core.navigation.SettingsNetworkRoute
import app.openscanner.core.navigation.SettingsRoute
import app.openscanner.core.navigation.SettingsSearchRoute
import app.openscanner.core.navigation.SettingsSectionRoute
import app.openscanner.core.navigation.StorageRoute
import app.openscanner.core.navigation.TrashRoute
import app.openscanner.core.navigation.detailPaneMetadata
import app.openscanner.core.navigation.listPaneMetadata
import app.openscanner.core.navigation.openDetail
import app.openscanner.core.ui.NetworkSlice
import app.openscanner.core.ui.SettingsSection
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The settings destinations (ADR-0014, Milestone R R.13, R.13b).
 *
 * The shell passes the collected sections in, and Metro passes every module's Network slice, so this installer knows the screens and
 * nothing else. The root is the five rooms; a room is a page of its sections and an Advanced page of its expert rows; the Network page
 * composes every consent; search reaches every row and opens the page that holds it.
 *
 * **The licences screen is registered here (1.1-16)**, beside the About section that links to it: a route
 * belongs with the screen that answers it, and the shell keeps only destinations no feature owns.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class SettingsEntries(
    private val sections: List<SettingsSection>,
    private val networkSlices: Set<NetworkSlice>,
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 200

    override fun EntryProviderScope<NavKey>.install() {
        // The list pane on a wide window, and the whole page on a phone (FR-UX-008). The open room is the one on top of the stack,
        // when it is a room, so its tile stays marked while its page is on screen.
        entry<SettingsRoute>(metadata = listPaneMetadata()) {
            SettingsScreen(
                sections = sections,
                selectedGroup = (navigator.current as? SettingsGroupRoute)?.groupId?.let(::settingsGroupNamed),
                onOpenGroup = { group -> navigator.openDetail(SettingsGroupRoute(groupId = group.name)) },
                onSearch = { navigator.goTo(SettingsSearchRoute()) },
            )
        }
        // One room's page (R.13). A name no room has closes itself rather than showing an empty pane.
        entry<SettingsGroupRoute>(metadata = detailPaneMetadata()) { route ->
            val group = settingsGroupNamed(route.groupId)
            if (group == null) {
                LaunchedEffect(route) { navigator.back() }
            } else {
                SettingsGroupScreen(
                    group = group,
                    sections = sections,
                    highlightEntryId = route.highlightEntryId,
                    onBack = { navigator.back() },
                    onSearch = { navigator.goTo(SettingsSearchRoute()) },
                    onOpenAdvanced = { navigator.goTo(SettingsAdvancedRoute(groupId = group.name)) },
                )
            }
        }
        // A room's Advanced page (R.13b, W2): its expert rows, behind the room's one Advanced row.
        entry<SettingsAdvancedRoute>(metadata = detailPaneMetadata()) { route ->
            val group = settingsGroupNamed(route.groupId)
            if (group == null) {
                LaunchedEffect(route) { navigator.back() }
            } else {
                SettingsAdvancedScreen(
                    group = group,
                    sections = sections,
                    highlightEntryId = route.highlightEntryId,
                    onBack = { navigator.back() },
                )
            }
        }
        // The Network page (R.13b): every consent that lets the app use the network, composed from the modules' slices.
        entry<SettingsNetworkRoute>(metadata = detailPaneMetadata()) { route ->
            SettingsNetworkScreen(
                slices = networkSlices.toList(),
                highlightEntryId = route.highlightEntryId,
                onBack = { navigator.back() },
            )
        }
        entry<SettingsSearchRoute> { route ->
            SettingsSearchScreen(
                sections = sections,
                networkSlices = networkSlices.toList(),
                initialQuery = route.query,
                onBack = { navigator.back() },
                // A result replaces the search on the stack, so Back from the page returns to Settings rather than to the search. The
                // page that holds the row opens (R.13b): the room, its Advanced page, or the Network page.
                onOpen = { item ->
                    val key: NavKey = when (item.page) {
                        SettingsSearchPage.ROOM -> SettingsGroupRoute(groupId = item.group.name, highlightEntryId = item.entryId)
                        SettingsSearchPage.ADVANCED -> SettingsAdvancedRoute(groupId = item.group.name, highlightEntryId = item.entryId)
                        SettingsSearchPage.NETWORK -> SettingsNetworkRoute(highlightEntryId = item.entryId)
                    }
                    navigator.replaceTop(key)
                },
            )
        }
        // The section route a saved stack may still hold; a room opens now in its own page.
        entry<SettingsSectionRoute>(metadata = detailPaneMetadata()) { route ->
            SettingsSectionDetail(
                section = sections.firstOrNull { it.id == route.sectionId },
                highlightEntryId = null,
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
            StorageScreen(onBack = { navigator.back() }, onOpenTrash = { navigator.goTo(TrashRoute) })
        }
    }
}
