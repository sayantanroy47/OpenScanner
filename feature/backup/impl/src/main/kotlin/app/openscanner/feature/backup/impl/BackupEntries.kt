// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.BackupRoute
import app.openscanner.core.navigation.EntryInstaller
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** The backup destination (FR-SND-013): Back up now, or Restore, as [BackupRoute.restore] says. Only the navigator comes in. */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class BackupEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 236

    override fun EntryProviderScope<NavKey>.install() {
        entry<BackupRoute> { route ->
            BackupScreen(
                restore = route.restore,
                onBack = { navigator.back() },
            )
        }
    }
}
