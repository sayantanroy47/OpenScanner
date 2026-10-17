// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.ToolsRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The Tools hub's navigation entry (ADR-0014).
 *
 * A tool the hub opens is pushed on top of the hub, so backing out of it returns here, and backing out of the hub returns to
 * the library it was opened from.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class ToolsEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 220

    override fun EntryProviderScope<NavKey>.install() {
        entry<ToolsRoute> {
            ToolsScreen(
                onBack = { navigator.back() },
                onOpen = { route -> navigator.goTo(route) },
            )
        }
    }
}
