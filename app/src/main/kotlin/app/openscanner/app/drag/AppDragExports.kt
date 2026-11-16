// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.drag

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.PageId

/**
 * The library's side of a drag (FR-UX-014): a PDF document is its own PDF, a scan is exported as a PDF through the same [ExportDocument]
 * Share uses, and a page is its original picture. Nothing is exported until the receiving app opens the address ([produce]); [describe]
 * reads the library only.
 */
class AppDragExports(
    private val documents: DocumentRepository,
    private val fileStore: FileStore,
    private val exportDocument: ExportDocument,
) : DragExports {
    override suspend fun describe(item: DragItem): DragDescription? = when (item) {
        is DragItem.Document -> {
            val document = document(item.documentId) ?: return null
            DragDescription(
                displayName = fileNameOf(document, "pdf"),
                mimeType = PDF_MIME,
                // A PDF document's size is known; a scan's is known only once it is exported.
                sizeBytes = if (document.kind == DocumentKind.PDF) documents.pdfFile(document.id)?.length() else null,
            )
        }

        is DragItem.Page -> {
            val document = document(item.documentId) ?: return null
            val picture = pictureOf(item) ?: return null
            DragDescription(displayName = fileNameOf(document, "jpg"), mimeType = JPEG_MIME, sizeBytes = picture.length())
        }
    }

    override suspend fun produce(item: DragItem): DragFile? = when (item) {
        is DragItem.Document -> {
            val document = document(item.documentId) ?: return null
            if (document.kind == DocumentKind.PDF) {
                val file = documents.pdfFile(document.id) ?: return null
                DragFile(file = file, mimeType = PDF_MIME, displayName = fileNameOf(document, "pdf"))
            } else {
                val artifact = exportDocument.export(document, ExportSpec(format = ExportFormat.PDF)).getOrNull() ?: return null
                DragFile(file = java.io.File(artifact.path), mimeType = artifact.mimeType, displayName = artifact.displayName)
            }
        }

        is DragItem.Page -> {
            val document = document(item.documentId) ?: return null
            val picture = pictureOf(item) ?: return null
            DragFile(file = picture, mimeType = JPEG_MIME, displayName = fileNameOf(document, "jpg"))
        }
    }

    private suspend fun document(documentId: String): Document? = documents.document(DocumentId(documentId))

    private fun pictureOf(item: DragItem.Page): java.io.File? =
        fileStore.originalFile(DocumentId(item.documentId), PageId(item.pageId)).takeIf { it.isFile }

    /** The document's title made safe for a file name: no separators, and never blank. */
    private fun fileNameOf(document: Document, extension: String): String {
        val title = document.title.replace(Regex("[/\\\\:*?\"<>|]"), "-").trim().ifBlank { "Document" }
        return "$title.$extension"
    }

    private companion object {
        const val PDF_MIME = "application/pdf"
        const val JPEG_MIME = "image/jpeg"
    }
}
