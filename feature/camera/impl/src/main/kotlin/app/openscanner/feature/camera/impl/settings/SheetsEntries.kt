// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.settings

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.SheetsAndLabelsRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The Sheets and labels destination (Milestone R, R.13). Its screen lives beside the Scanning settings that link to it, because it
 * prints from the camera's own sheet writers.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class SheetsEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 201

    override fun EntryProviderScope<NavKey>.install() {
        entry<SheetsAndLabelsRoute> {
            SheetsAndLabelsScreen(onBack = { navigator.back() })
        }
    }
}
