// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.ArchivalImagesRoute
import app.openscanner.core.navigation.FlowToPdfRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.ImagesToPdfRoute
import app.openscanner.core.navigation.PdfToImagesRoute
import app.openscanner.core.navigation.PdfToOfficeRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The conversion tools' navigation entries (ADR-0014).
 *
 * Both tools return to the Tools hub when they finish or are backed out of, because the hub is where they were opened from.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class ConvertEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 210

    override fun EntryProviderScope<NavKey>.install() {
        entry<ImagesToPdfRoute> {
            ImagesToPdfScreen(
                onBack = { navigator.back() },
                onDone = { navigator.back() },
            )
        }
        entry<PdfToImagesRoute> {
            PdfToImagesScreen(onBack = { navigator.back() })
        }
        entry<PdfToOfficeRoute> {
            PdfToOfficeScreen(onBack = { navigator.back() })
        }
        entry<ArchivalImagesRoute> {
            ArchivalImagesScreen(onBack = { navigator.back() })
        }
        entry<FlowToPdfRoute> { route ->
            FlowToPdfScreen(kind = route.kind, onBack = { navigator.back() })
        }
    }
}
