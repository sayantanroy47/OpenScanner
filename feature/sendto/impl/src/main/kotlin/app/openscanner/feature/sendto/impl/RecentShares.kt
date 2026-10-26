// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.ComponentName
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.RecentShareRules
import app.openscanner.core.datastore.sendto.RecentShareTarget
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.feature.sendto.api.RecentShareControl
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * The recent share targets, kept in the send settings (Milestone R, R.9, D8). Recording is a read-modify-write of the settings file,
 * which the DataStore runs as one update, so two shares that finish together cannot drop each other's entry.
 */
@ContributesBinding(AppScope::class, binding = binding<RecentShareControl>())
@SingleIn(AppScope::class)
@Inject
class RecentShares(
    private val settings: TypedSettingsStore<SendToSettings>,
) : RecentShareControl {
    override suspend fun record(component: ComponentName) {
        val target = RecentShareTarget(component.packageName, component.className, System.currentTimeMillis())
        settings.update { it.copy(recentShareTargets = RecentShareRules.recorded(it.recentShareTargets, target)) }
    }

    override suspend fun clear() {
        settings.update { it.copy(recentShareTargets = RecentShareRules.cleared()) }
    }
}
