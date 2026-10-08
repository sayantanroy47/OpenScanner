// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.model.Document
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The plain text export (FR-CNV-004).
 *
 * The one export whose input is not the page images. It writes the recognised text of the pages in the
 * requested range, in reading order, which is what a user who wants to paste a receipt into a
 * spreadsheet actually needs - a PDF of a receipt is no use for that.
 *
 * A page with no text is skipped rather than emitting an empty page, because a text file with three
 * blank pages in it is worse than one without. The form feed that separates pages is
 * [app.openscanner.engine.ocr.OcrText.PAGE_SEPARATOR]'s, so the text and the PDF layer agree on where
 * a page ends.
 */
class TextExporter(
    private val dispatchers: AppDispatchers,
    /** The recognised text of a page of [document], or null when it has none. */
    private val textOf: suspend (document: Document, pageIndex: Int) -> String?,
) : Exporter {
    override val format: ExportFormat = ExportFormat.TXT

    override suspend fun export(
        document: Document,
        pages: List<ExportPage>,
        spec: ExportSpec,
        destination: String,
    ): ExportArtifact = withContext(dispatchers.io) {
        if (pages.isEmpty()) throw ExportException("export_no_pages")

        val texts = pages.mapNotNull { page -> textOf(document, page.index)?.takeIf { it.isNotBlank() } }
        if (texts.isEmpty()) {
            // Not a failure: a document with no recognised text has no text to export, and a blank file
            // would be a worse answer than saying so.
            throw ExportException("export_no_text")
        }

        val stem = FilenameTemplate.sanitise(
            FilenameTemplate.resolve(spec.filename ?: FilenameTemplate.DEFAULT, document, pages.size),
        )
        val target = File(destination)
        target.parentFile?.mkdirs()
        val body = texts.joinToString(app.openscanner.engine.ocr.OcrText.PAGE_SEPARATOR)
        val written = writeTextAtomically(target, body)
        ExportArtifact(
            path = written,
            format = format,
            mimeType = format.mimeType,
            sizeBytes = target.length(),
            displayName = FilenameTemplate.withExtension(stem, format),
        )
    }

    /** The same tmp-then-rename discipline the rest of the app uses (ARD 7.5). */
    private fun writeTextAtomically(target: File, body: String): String {
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeText(body, Charsets.UTF_8)
        if (!temp.renameTo(target)) {
            target.delete()
            if (!temp.renameTo(target)) {
                temp.delete()
                throw ExportException("export_write_failed")
            }
        }
        return target.absolutePath
    }
}
