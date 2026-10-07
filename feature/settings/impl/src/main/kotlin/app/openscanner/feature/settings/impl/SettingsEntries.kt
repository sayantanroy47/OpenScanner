// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LicensesRoute
import app.openscanner.core.navigation.SettingsRoute
import app.openscanner.core.ui.SettingsSection

/**
 * The settings destinations (ADR-0014).
 *
 * The shell passes the collected sections in, so this installer knows the screens and nothing else.
 *
 * **The licences screen is registered here (1.1-16)**, beside the About section that links to it: a route
 * belongs with the screen that answers it, and the shell keeps only destinations no feature owns.
 */
class SettingsEntries(
    private val sections: List<SettingsSection>,
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 200

    override fun EntryProviderScope<NavKey>.install() {
        entry<SettingsRoute> {
            SettingsScreen(sections = sections)
        }
        entry<LicensesRoute> {
            LicensesEntryScreen(onBack = { navigator.back() })
        }
    }
}
