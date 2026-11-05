// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.PdfToImagesRoute
import app.openscanner.core.navigation.PdfToOfficeRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.SingleIn

/*
 * The two PDF conversions on a PDF document's "Do more" sheet (R.6). Each opens its screen on the document it was started from (A12c-404);
 * the person can still change the file on the screen. A scanned document is offered them too (A5-018): it has no PDF of its own, so the
 * screen reads its searchable PDF, exported with its recognised text by the same exporter Share and a drag use (`AppDragExports`), and
 * converts that. Nothing is added to the library for it.
 */

/** PDF to pictures, one picture per page (FR-CNV-002). */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object PdfToImagesDocumentAction : DocumentAction {
    override val id: String = "pdf.to-images"
    override val order: Int = 60
    override val labelRes: Int = R.string.os_feature_convert_impl_tool_pdf_to_images_title
    override val icon: ImageVector get() = OsIcons.Page
    override fun isAvailable(document: Document): Boolean = convertible(document)
    override fun destination(document: Document): NavKey = PdfToImagesRoute(documentId = document.id.value)
}

/** PDF to document: Word, slides, web page, Markdown, JSON or EPUB, with the layout kept (FR-CNV-006). */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object PdfToOfficeDocumentAction : DocumentAction {
    override val id: String = "pdf.to-office"
    override val order: Int = 61
    override val labelRes: Int = R.string.os_feature_convert_impl_tool_pdf_to_office_title
    override val icon: ImageVector get() = OsIcons.Page
    override fun isAvailable(document: Document): Boolean = convertible(document)
    override fun destination(document: Document): NavKey = PdfToOfficeRoute(documentId = document.id.value)
}

/** A PDF, or a scan with pages to export: a scan is converted through its searchable PDF (A5-018). */
internal fun convertible(document: Document): Boolean = document.kind == DocumentKind.PDF || document.pageCount > 0
