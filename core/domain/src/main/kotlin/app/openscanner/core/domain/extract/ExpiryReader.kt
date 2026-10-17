// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.domain.naming.ExtractedFieldRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.ocr.OcrDocumentCodec
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale

/**
 * Gathers what [ExpirySuggester] reads for one document: the lines of its recognised text, page by page, and its extracted date (M2 6.6,
 * FR-LIB-015).
 *
 * A page with no recognised text (not read yet, or read with nothing on it) contributes no lines, so a document whose text is still being
 * read gets no suggestion until it is. Nothing here writes: a suggestion is only offered, and the person's tap is what sets it.
 */
class ExpiryReader(
    private val documents: DocumentRepository,
    private val fileStore: FileStore,
    private val extracted: ExtractedFieldRepository,
    private val dispatchers: AppDispatchers,
) {
    /** The expiry suggested for [document] today, or null when its text gives none. */
    suspend fun suggestFor(document: DocumentId, locale: Locale, today: LocalDate): ExpirySuggester.Suggestion? =
        withContext(dispatchers.io) {
            val lines = documents.pages(document).flatMap { page ->
                fileStore.readText(fileStore.ocrFile(document, page.id)).getOrNull()
                    ?.let { OcrDocumentCodec.decode(it) }
                    ?.lines
                    ?.map { it.text }
                    .orEmpty()
            }
            val extractedDate = extracted.get(document)
                .firstOrNull { it.field == MetadataField.DATE }
                ?.value
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ExpirySuggester.suggest(lines, extractedDate, locale, today)
        }
}
