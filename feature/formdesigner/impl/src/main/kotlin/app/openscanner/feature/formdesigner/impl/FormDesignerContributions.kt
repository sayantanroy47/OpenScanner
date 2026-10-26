// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.formdesigner.impl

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
import app.openscanner.core.navigation.PdfFormDesignerRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/*
 * The form designer's entry points (M4 4.2): a document action on a PDF's screen, a Tools hub entry, and the navigation entry the two
 * open. Each one is a contribution, so the app's graph names none of them.
 */

/** Making a PDF fillable, from the document screen's actions. Applies to PDF documents only (a form is made of a PDF). */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object MakeFillableDocumentAction : DocumentAction {
    override val id: String = "pdf.form-designer"
    override val order: Int = 70
    override val labelRes: Int = R.string.os_feature_formdesigner_impl_action_designer
    override val icon: ImageVector get() = OsIcons.Edit
    // A scan is offered it too: it goes through the PDF copy step first (needsPdf).
    override val needsPdf: Boolean = true
    override fun isAvailable(document: Document): Boolean = true
    override fun destination(document: Document): NavKey = PdfFormDesignerRoute(document.id.value)
}

/** The form designer in the Tools hub: it asks for a PDF first, then opens its designer. */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class FormDesignerTool : ToolDescriptor {
    override val id: String = "edit.pdf-form-designer"
    override val needsPdf: Boolean = true
    override val group: ToolGroup = ToolGroup.PAGES
    override val titleRes: Int = R.string.os_feature_formdesigner_impl_tool_title
    override val subtitleRes: Int = R.string.os_feature_formdesigner_impl_tool_subtitle
    override val icon: ImageVector = OsIcons.Edit
    override val order: Int = 70
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? = documentId?.let { PdfFormDesignerRoute(documentId = it) }
}

/**
 * The designer's navigation entry. "Back" returns to the screen that opened it, or to the library when there is none, as the page
 * tools do.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
class FormDesignerEntries
    @Inject
    constructor(
        private val navigator: AppNavigator,
    ) : EntryInstaller {
        override val order: Int = 125

        override fun EntryProviderScope<NavKey>.install() {
            entry<PdfFormDesignerRoute> { route ->
                FormDesignerScreen(documentId = DocumentId(route.documentId), onBack = { back() })
            }
        }

        private fun back() {
            if (!navigator.back()) navigator.replaceAll(LibraryRoute)
        }
    }
