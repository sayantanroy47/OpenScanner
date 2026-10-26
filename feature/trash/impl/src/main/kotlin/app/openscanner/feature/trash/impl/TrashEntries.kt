// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.trash.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.TrashRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The Trash destination (Milestone R, phase R.2). Trash left `feature:library` when it became one list for every kind
 * (D3): the Library, Rules, Storage and any other owning screen open the same [TrashRoute], and the route belongs with
 * the screen that answers it.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class TrashEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 105

    override fun EntryProviderScope<NavKey>.install() {
        entry<TrashRoute> {
            TrashScreen(onBack = { navigator.back() })
        }
    }
}
