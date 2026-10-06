package app.openscanner.feature.settings.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.SettingsRoute
import app.openscanner.core.ui.SettingsSection
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject

/**
 * The settings destination (IMPLEMENTATION_PLAN §3.3).
 *
 * The shell passes the collected sections in, so this installer knows the screen and nothing else.
 */
@Inject
@ContributesIntoSet(AppScope::class)
class SettingsEntries(
    private val sections: Set<SettingsSection>,
) : EntryInstaller {
    override val order: Int = 200

    override fun EntryProviderScope<NavKey>.install() {
        entry<SettingsRoute> {
            SettingsScreen(sections = sections.toList())
        }
    }
}
