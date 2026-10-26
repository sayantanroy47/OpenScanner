// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.ArchivalImagesRoute
import app.openscanner.core.navigation.ConvertFileRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.FlowToPdfRoute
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
 * The converters return to where they were opened from when they finish or are backed out of: the Tools hub, or the "Convert a file"
 * picker that picked their file (R.14b).
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class ConvertEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 210

    override fun EntryProviderScope<NavKey>.install() {
        entry<ConvertFileRoute> {
            ConvertFileScreen(
                onBack = { navigator.back() },
                onOpen = { navigator.goTo(it) },
            )
        }
        entry<ImagesToPdfRoute> { route ->
            ImagesToPdfScreen(
                onBack = { navigator.back() },
                onDone = { navigator.back() },
                pickedUri = route.pickedUri,
            )
        }
        entry<PdfToImagesRoute> { route ->
            PdfToImagesScreen(
                onBack = { navigator.back() },
                documentId = route.documentId,
                pickedUri = route.pickedUri,
            )
        }
        entry<PdfToOfficeRoute> { route ->
            PdfToOfficeScreen(
                onBack = { navigator.back() },
                documentId = route.documentId,
                pickedUri = route.pickedUri,
            )
        }
        entry<ArchivalImagesRoute> { route ->
            ArchivalImagesScreen(
                onBack = { navigator.back() },
                pickedUri = route.pickedUri,
            )
        }
        entry<FlowToPdfRoute> { route ->
            FlowToPdfScreen(
                kind = route.kind,
                onBack = { navigator.back() },
                pickedUri = route.pickedUri,
            )
        }
    }
}
