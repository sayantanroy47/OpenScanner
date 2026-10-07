// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.SettingsRoute
import app.openscanner.core.ui.SettingsSection

/**
 * The settings destination (ADR-0014).
 *
 * The shell passes the collected sections in, so this installer knows the screen and nothing else.
 */
class SettingsEntries(private val sections: List<SettingsSection>) : EntryInstaller {
    override val order: Int = 200

    override fun EntryProviderScope<NavKey>.install() {
        entry<SettingsRoute> {
            SettingsScreen(sections = sections)
        }
    }
}
