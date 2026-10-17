// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.EditorRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.IdPhotoRoute
import app.openscanner.core.navigation.ImportRoute
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.NavScoped
import app.openscanner.core.navigation.PageViewerRoute
import app.openscanner.core.navigation.ShareRoute
import app.openscanner.core.navigation.TableRoute
import app.openscanner.core.navigation.VerifyRoute
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.feature.document.impl.evidence.VerifyScreen
import app.openscanner.feature.document.impl.table.TableScreen
import app.openscanner.feature.document.impl.viewer.PageViewerScreen
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The document destination (ADR-0014).
 *
 * The route carries the id, because "which document" is a navigation argument rather than app state.
 * Everything else arrives through the constructor, so `app` is still the only module that knows this
 * feature exists.
 *
 * ## It went from four constructor parameters to one (1.1-19 step 5)
 *
 * It used to take a `DocumentSession`, a `DocumentRepository` and a `DocumentActions` and pass all three
 * to the screen. The screen's ViewModel is injected now, and the id travels in `CreationExtras`, so the
 * **only** thing a navigation installer needs is the navigator. That is the clearest measure of what the
 * migration bought: a class whose job is navigation now contains navigation and nothing else.
 *
 * ## `Edit` reaches the editor through the navigation module, not through the feature (1.2-07)
 *
 * The board's document screen has an `Edit` action and the editor is another feature's module. `EditorRoute`
 * comes from `core:navigation`, and the destination is installed by `feature:editor:impl` — so this module
 * depends on **neither** the editor's implementation nor its `api`, and it does not need to. Navigation types
 * live in the shared module precisely so two features can point at each other without knowing each other, and
 * `checkModuleGraph` would have refused the alternative.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class DocumentEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 150

    override fun EntryProviderScope<NavKey>.install() {
        entry<DocumentRoute> { route ->
            // Scoped so the library card's cover can land on the first page (idea board 25).
            NavScoped {
                DocumentScreenHost(
                    documentId = DocumentId(route.documentId),
                    // Back, not "go to the library": pushing the library on top left the stack growing on every visit.
                    onBack = { if (!navigator.back()) navigator.replaceAll(LibraryRoute) },
                    onShare = { navigator.goTo(ShareRoute(route.documentId)) },
                    // The page id is the *screen's* to supply — it is the one that knows which page the user is
                    // looking at — so this lambda receives it rather than inventing one.
                    onEdit = { pageId -> navigator.goTo(EditorRoute(route.documentId, pageId)) },
                    onReadText = { pageId -> navigator.goTo(PageViewerRoute(route.documentId, pageId)) },
                    onInsertFile = { navigator.goTo(ImportRoute(target = route.documentId)) },
                    onMakeIdPhoto = { pageId -> navigator.goTo(IdPhotoRoute(route.documentId, pageId)) },
                    onOpenTable = { pageId -> navigator.goTo(TableRoute(route.documentId, pageId)) },
                    onVerify = { navigator.goTo(VerifyRoute(route.documentId)) },
                    onAddPages = { navigator.goTo(CameraRoute(documentId = route.documentId)) },
                    // Another document from the see-also and linked lists opens as a document of its own (M6 6.3).
                    onOpenDocument = { id -> navigator.goTo(DocumentRoute(id)) },
                )
            }
        }
        entry<VerifyRoute> { route ->
            VerifyScreen(
                documentId = DocumentId(route.documentId),
                onBack = { if (!navigator.back()) navigator.replaceAll(DocumentRoute(route.documentId)) },
                onShare = { navigator.goTo(ShareRoute(route.documentId)) },
            )
        }
        entry<TableRoute> { route ->
            TableScreen(
                documentId = DocumentId(route.documentId),
                pageId = PageId(route.pageId),
                onBack = { if (!navigator.back()) navigator.replaceAll(DocumentRoute(route.documentId)) },
                onShare = { navigator.goTo(ShareRoute(route.documentId)) },
            )
        }
        entry<PageViewerRoute> { route ->
            PageViewerScreen(
                documentId = DocumentId(route.documentId),
                startPageId = PageId(route.pageId),
                query = route.query,
                onBack = { navigator.back() },
            )
        }
    }
}

/** A named composable for the entry, so the `entry {}` lambda stays a one-liner. */
@Composable
private fun DocumentScreenHost(
    documentId: DocumentId,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onEdit: (String) -> Unit,
    onReadText: (String) -> Unit,
    onInsertFile: () -> Unit,
    onMakeIdPhoto: (String) -> Unit,
    onOpenTable: (String) -> Unit,
    onVerify: () -> Unit,
    onAddPages: () -> Unit,
    onOpenDocument: (String) -> Unit,
) {
    DocumentScreen(
        documentId = documentId,
        onBack = onBack,
        onShare = onShare,
        onEdit = onEdit,
        onReadText = onReadText,
        onInsertFile = onInsertFile,
        onMakeIdPhoto = onMakeIdPhoto,
        onOpenTable = onOpenTable,
        onVerify = onVerify,
        onAddPages = onAddPages,
        onOpenDocument = onOpenDocument,
        undoHost = LocalUndoHost.current,
    )
}
