// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.layout.LocalDockClearance
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.RecipesRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.ExternalViewerRoute
import app.openscanner.core.navigation.ImportRoute
import app.openscanner.core.navigation.InboxRoute
import app.openscanner.core.navigation.KitRoute
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.NavScoped
import app.openscanner.core.navigation.PdfMergeRoute
import app.openscanner.core.navigation.PersonRoute
import app.openscanner.core.navigation.SearchRoute
import app.openscanner.core.navigation.ShareRoute
import app.openscanner.core.navigation.ShelfRoute
import app.openscanner.core.navigation.SmartFolderRoute
import app.openscanner.core.navigation.ToolsRoute
import app.openscanner.core.navigation.TrashRoute
import app.openscanner.core.navigation.listPaneMetadata
import app.openscanner.core.navigation.openDetail
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsFileDropTarget
import app.openscanner.feature.library.impl.importing.ImportScreen
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The library's navigation entries (ADR-0014).
 *
 * It receives exactly what its screens need, so the library depends on `core:data` and `core:domain` and
 * on no other feature. Adding this module to the build makes the screens reachable; nothing else changes.
 *
 * **The trash was registered here until Milestone R (R.2)**, when it became one Trash for every kind and moved
 * to `feature:trash`, which now answers [TrashRoute]. The library only opens it.
 *
 * ## Contributed, not named (1.1-19)
 *
 * This is the **first feature module to contribute itself to the app's graph**. Until now,
 * `ShellContributions.appContainerEntryInstallers` constructed it by hand, naming `navigator`,
 * `repository` and `actions` for it — so this module's dependencies were written down in `app`, and a
 * forgotten line meant screens that silently did not exist.
 *
 * [Inject] is what makes the constructor the wiring: Metro reads the three parameters and resolves each
 * from `AppGraph`, whose `@Provides` methods take them from `AppContainer`. **`app` no longer names this
 * class at all**, which is the property ADR-0014 calls "add, don't edit" and which the hand-written list
 * never actually delivered.
 *
 * ## Why `@Inject` is on its own line, and the body is indented one extra step
 *
 * Metro's examples write `class LibraryEntries @Inject constructor(...) : EntryInstaller`, and **ktlint
 * rejects that form** with `Expected newline before annotation`. Putting `@Inject` on its own line satisfies
 * that rule and then trips `indent`, which expects the body of a class with a multi-line header at 8 rather
 * than 4. The shape below satisfies both. It reads oddly, and it is what this project's own gates require —
 * no rule is suppressed and no `@Suppress` was added to get around it.
 *
 * A future contributor who shortens the header can drop the extra indent with it.
 *
 * ## It no longer receives a repository or an actions object (1.1-19 step 5)
 *
 * It used to take three parameters and hand two of them to its screens. Now the screens' ViewModels are
 * injected, so the only thing this installer needs is the navigator — which is the clearest way to see
 * what the migration bought: a navigation installer that installs navigation.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class LibraryEntries
    @Inject
    constructor(
        private val navigator: AppNavigator,
    ) : EntryInstaller {
        override val order: Int = 100

        override fun EntryProviderScope<NavKey>.install() {
            // The list pane of the list-detail scene on a wide window (FR-UX-008); on a phone it is drawn alone, as
            // before.
            entry<LibraryRoute>(metadata = listPaneMetadata()) {
                // Scoped so a card's cover can travel into the document screen (idea board 25).
                NavScoped {
                    Box(Modifier.fillMaxSize()) {
                        // A PDF or picture dropped on the library starts an import of those files (FR-UX-014).
                        OsFileDropTarget(
                            onDrop = { uris -> navigator.goTo(ImportRoute(dropped = uris.map(Uri::toString))) },
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            LibraryScreen(
                                onOpenDocument = { documentId -> navigator.openDetail(DocumentRoute(documentId.value)) },
                                onRunRecipe = { documentIds -> navigator.goTo(RecipesRoute(documentIds = documentIds.map { it.value })) },
                                onMergePdfs = { ids -> navigator.goTo(PdfMergeRoute(documentIds = ids.map { it.value })) },
                                onShareDocuments = { ids ->
                                    ids.firstOrNull()?.let { first ->
                                        navigator.goTo(ShareRoute(documentId = first.value, moreDocumentIds = ids.drop(1).map { it.value }))
                                    }
                                },
                                onOpenTrash = { navigator.goTo(TrashRoute) },
                                onScan = { navigator.goTo(CameraRoute()) },
                                onResumeDraft = { documentId ->
                                    navigator.goTo(CameraRoute(documentId = documentId.value))
                                },
                                onSearch = { navigator.goTo(SearchRoute) },
                                onOpenOutside = { uri -> navigator.goTo(ExternalViewerRoute(uri)) },
                                onImport = { navigator.goTo(ImportRoute()) },
                                undoHost = LocalUndoHost.current,
                                onOpenShelf = { navigator.goTo(ShelfRoute) },
                                onOpenKit = { id -> navigator.goTo(KitRoute(id.value)) },
                                onOpenPerson = { id -> navigator.goTo(PersonRoute(id.value)) },
                                onOpenSmartFolder = { id -> navigator.goTo(SmartFolderRoute(id)) },
                                onOpenSuggestions = { navigator.goTo(InboxRoute) },
                            )
                        }
                        // Once, after five files have gone out of the app: one question and a link (M1 1.25-04).
                        // The card sits above the dock where one stands over the library (LocalDockClearance), and the navigation bar.
                        ReviewPromptHost(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(bottom = LocalDockClearance.current),
                        )
                    }
                }
            }
            entry<ImportRoute> { route ->
                ImportScreen(
                    target = route.target?.let(::DocumentId),
                    workId = route.workId,
                    dropped = route.dropped,
                    held = route.held,
                    onBack = { navigator.back() },
                    onOpenDocument = { documentId ->
                        navigator.replaceAll(LibraryRoute, DocumentRoute(documentId.value))
                    },
                )
            }
        }
    }
