// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.OneNoteSectionRoute
import app.openscanner.core.navigation.SharePointLibraryRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The two pickers' screens (FR-SND-009, FR-SND-014). Settings, Destinations opens them from a Microsoft row that is
 * connected; the keys
 * live in `core:navigation` so the settings screen can name them without depending on this module.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class MicrosoftEntries(private val navigator: AppNavigator) : EntryInstaller {
    override val order: Int = 170

    override fun EntryProviderScope<NavKey>.install() {
        entry<SharePointLibraryRoute> {
            SharePointLibraryScreen(onBack = { navigator.back() })
        }
        entry<OneNoteSectionRoute> {
            OneNoteSectionScreen(onBack = { navigator.back() })
        }
    }
}
