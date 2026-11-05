// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.PdfContentEditRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * Editing a PDF's content (phase 5.5, FR-PDF-012) as a [DocumentAction]: the viewer's tools menu and the document screen offer it for
 * any document, and it opens the content editor. Scans are offered it too, as the Tools hub already opens it on them (R.6).
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object ContentEditPdfAction : DocumentAction {
    override val id: String = "pdf.edit-content"
    override val needsPdf: Boolean = true
    override val order: Int = 70
    override val labelRes: Int = R.string.os_feature_viewer_impl_action_edit
    override val icon: ImageVector get() = OsIcons.Edit
    override fun isAvailable(document: Document): Boolean = true
    override fun destination(document: Document): NavKey = PdfContentEditRoute(document.id.value)
}

/**
 * The Tools hub entry for Edit content (FR-PDF-012): it asks which document first, as the other document tools do, and opens the same
 * editor the viewer's menu opens. It is filed in the Pages group, beside the other tools that change a PDF's pages.
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class ContentEditTool : ToolDescriptor {
    override val id: String = "edit.pdf-content"
    override val needsPdf: Boolean = true
    override val group: ToolGroup = ToolGroup.PAGES
    override val titleRes: Int = R.string.os_feature_viewer_impl_tool_content_title
    override val subtitleRes: Int = R.string.os_feature_viewer_impl_tool_content_subtitle
    override val icon: ImageVector = OsIcons.Edit
    override val order: Int = 40
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? = documentId?.let { PdfContentEditRoute(documentId = it) }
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
