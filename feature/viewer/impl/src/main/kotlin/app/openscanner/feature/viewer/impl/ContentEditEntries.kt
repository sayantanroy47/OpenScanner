// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.PdfContentEditRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Editing a PDF's content (phase 5.5, FR-PDF-012) as a [DocumentAction]: the viewer's tools menu and the document screen offer it for
 * a PDF, and it opens the content editor. A scan document never offers it.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object ContentEditPdfAction : DocumentAction {
    override val id: String = "pdf.edit-content"
    override val order: Int = 70
    override val labelRes: Int = R.string.os_feature_viewer_impl_action_edit
    override val icon: ImageVector get() = OsIcons.Edit
    override fun isAvailable(document: Document): Boolean = document.kind == DocumentKind.PDF
    override fun destination(document: Document): NavKey = PdfContentEditRoute(document.id.value)
}

/** The content editor's navigation entry: "back" returns to the screen that opened it, or to the library when there is none. */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class ContentEditEntries
    @Inject
    constructor(
        private val navigator: AppNavigator,
    ) : EntryInstaller {
        override val order: Int = 156

        override fun EntryProviderScope<NavKey>.install() {
            entry<PdfContentEditRoute> { route ->
                ContentEditScreen(documentId = DocumentId(route.documentId), onBack = { back() })
            }
        }

        private fun back() {
            if (!navigator.back()) navigator.replaceAll(LibraryRoute)
        }
    }
