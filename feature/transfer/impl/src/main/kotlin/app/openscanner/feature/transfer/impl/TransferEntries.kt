// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.TransferRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** The transfer screen's navigation entry (FR-SND-016, ADR-0014). The screen takes its data from its own ViewModel. */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class TransferEntries
    @Inject
    constructor(
        private val navigator: AppNavigator,
    ) : EntryInstaller {
        override val order: Int = 130

        override fun EntryProviderScope<NavKey>.install() {
            entry<TransferRoute> { route ->
                TransferScreen(onBack = { navigator.back() }, documentId = route.documentId)
            }
        }
    }
