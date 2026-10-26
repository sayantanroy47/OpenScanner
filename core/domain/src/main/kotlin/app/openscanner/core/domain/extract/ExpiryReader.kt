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
import java.util.concurrent.ConcurrentHashMap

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
    /**
     * The last answer per document, with what it was worked out from. The answer only changes when one of the pages' text
     * files changes or the extracted date, the locale or the day does, so a list that asks again on every document write is
     * served from here instead of reading and parsing every page's text again.
     */
    private val answers = ConcurrentHashMap<String, Answer>()

    /** The expiry suggested for [document] today, or null when its text gives none. */
    suspend fun suggestFor(document: DocumentId, locale: Locale, today: LocalDate): ExpirySuggester.Suggestion? =
        withContext(dispatchers.io) {
            val pages = documents.pages(document)
            val files = pages.map { page -> fileStore.ocrFile(document, page.id) }
            val extractedDate = extracted.get(document)
                .firstOrNull { it.field == MetadataField.DATE }
                ?.value
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val key = Key(
                stamps = files.map { it.lastModified() to it.length() },
                extractedDate = extractedDate,
                locale = locale.toLanguageTag(),
                today = today,
            )
            answers[document.value]?.takeIf { it.key == key }?.let { return@withContext it.suggestion }

            val lines = files.flatMap { file ->
                fileStore.readText(file).getOrNull()
                    ?.let { OcrDocumentCodec.decode(it) }
                    ?.lines
                    ?.map { it.text }
                    .orEmpty()
            }
            val suggestion = ExpirySuggester.suggest(lines, extractedDate, locale, today)
            answers[document.value] = Answer(key, suggestion)
            suggestion
        }

    /** What an answer was worked out from: each page's text file as it was (its time and length), and the other inputs. */
    private data class Key(
        val stamps: List<Pair<Long, Long>>,
        val extractedDate: LocalDate?,
        val locale: String,
        val today: LocalDate,
    )

    private class Answer(val key: Key, val suggestion: ExpirySuggester.Suggestion?)
}
