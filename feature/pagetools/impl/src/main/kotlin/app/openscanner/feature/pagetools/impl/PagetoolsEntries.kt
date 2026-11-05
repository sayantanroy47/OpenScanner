// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.PdfCompressRoute
import app.openscanner.core.navigation.PdfExpertCompressRoute
import app.openscanner.core.navigation.PdfMergeRoute
import app.openscanner.core.navigation.PdfOrganizeRoute
import app.openscanner.core.navigation.PdfProtectRoute
import app.openscanner.core.navigation.PdfSplitRoute
import app.openscanner.core.navigation.PdfUnlockRoute
import app.openscanner.core.navigation.PdfWorkbenchRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The page tools' navigation entries (ADR-0014). Each screen is reached through its route key, and "back" returns to the
 * screen that opened it, or to the library when there is none, as the document screen does.
 *
 * Contributed to the app's graph, not named by it: adding this module makes the six screens reachable.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class PagetoolsEntries
    @Inject
    constructor(
        private val navigator: AppNavigator,
    ) : EntryInstaller {
        override val order: Int = 120

        override fun EntryProviderScope<NavKey>.install() {
            entry<PdfOrganizeRoute> { route ->
                PageOrganizeScreen(documentId = DocumentId(route.documentId), onBack = { back() })
            }
            entry<PdfMergeRoute> { route ->
                MergeScreen(
                    initialDocumentId = route.initialDocumentId?.let { DocumentId(it) },
                    initialDocumentIds = route.documentIds.map { DocumentId(it) },
                    onBack = { back() },
                    onDone = { back() },
                    onOpenDocument = { id -> navigator.goTo(DocumentRoute(id)) },
                )
            }
            entry<PdfSplitRoute> { route ->
                SplitScreen(
                    documentId = DocumentId(route.documentId),
                    onBack = { back() },
                    onDone = { back() },
                    onOpenDocument = { id -> navigator.goTo(DocumentRoute(id)) },
                )
            }
            entry<PdfCompressRoute> { route ->
                CompressScreen(
                    documentId = DocumentId(route.documentId),
                    onBack = { back() },
                    onDone = { back() },
                    onExpert = { navigator.goTo(PdfExpertCompressRoute(route.documentId)) },
                    onOpenDocument = { id -> navigator.goTo(DocumentRoute(id)) },
                )
            }
            entry<PdfExpertCompressRoute> { route ->
                ExpertCompressScreen(documentId = DocumentId(route.documentId), onBack = { back() }, onDone = { back() })
            }
            entry<PdfProtectRoute> { route ->
                ProtectScreen(
                    documentId = DocumentId(route.documentId),
                    onBack = { back() },
                    onDone = { back() },
                    onOpenDocument = { id -> navigator.goTo(DocumentRoute(id)) },
                )
            }
            entry<PdfUnlockRoute> { route ->
                UnlockScreen(
                    documentId = DocumentId(route.documentId),
                    onBack = { back() },
                    onDone = { back() },
                    onOpenDocument = { id -> navigator.goTo(DocumentRoute(id)) },
                )
            }
            entry<PdfWorkbenchRoute> { route ->
                PageWorkbenchScreen(
                    initialDocumentId = route.documentId?.let { DocumentId(it) },
                    initialTab = route.tab,
                    onBack = { back() },
                    // "Open the result" shows the document the run made, as the other tools' results do.
                    onOpenDocument = { id -> navigator.goTo(DocumentRoute(id)) },
                    onOrganize = { id -> navigator.goTo(PdfOrganizeRoute(id.value)) },
                )
            }
        }

        private fun back() {
            if (!navigator.back()) navigator.replaceAll(LibraryRoute)
        }
    }
