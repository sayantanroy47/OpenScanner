// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.database.DocumentDao
import app.openscanner.core.database.DocumentTypeCountRow
import app.openscanner.core.model.DocumentType

/**
 * The longest first line kept, in characters (Milestone R, R.5): long enough to recognise a document by, short enough for one
 * line under a title on the library's card.
 */
internal const val FIRST_LINE_CHARS = 48

/** How many documents the library's backfill reads the text of in one go, so opening a large library never stalls on it. */
internal const val FIRST_LINE_BATCH = 200

private val WHITESPACE = Regex("\\s+")

/** Three letters in a row: less than that is an OCR fragment ("I", "|:"), not a line anyone would recognise a page by. */
private val LETTER_RUN = Regex("\\p{L}{3}")

/**
 * The first line of a document's recognised text: the first line that is not blank, of its pages in page order, with its inner
 * spaces collapsed and trimmed to [FIRST_LINE_CHARS]. Null when no page has such a line. A blank line is never a first line, so a
 * page that starts with a gap still shows what is written under it. A line without three letters in a row is a recognition
 * fragment, so it is passed over the same way.
 */
internal fun firstLineOf(pageTexts: List<String>): String? {
    for (text in pageTexts) {
        for (raw in text.lineSequence()) {
            val line = raw.trim().replace(WHITESPACE, " ")
            if (line.isNotEmpty() && LETTER_RUN.containsMatchIn(line)) return line.take(FIRST_LINE_CHARS)
        }
    }
    return null
}

/** How many pages' text [firstLineOfDocument] reads at a time. */
private const val FIRST_LINE_CHUNK = 4

/**
 * The first line of a document's recognised text, as [firstLineOf] works it out, read a few pages at a time from the front and
 * stopping at the first page that has one. Saving one page's text then costs a read of the first pages, not of the whole document,
 * which made the OCR of a long document quadratic.
 */
internal suspend fun firstLineOfDocument(documents: DocumentDao, documentId: String): String? {
    var offset = 0
    while (true) {
        val chunk = documents.pageTextsFrom(documentId, FIRST_LINE_CHUNK, offset)
        firstLineOf(chunk)?.let { return it }
        if (chunk.size < FIRST_LINE_CHUNK) return null
        offset += FIRST_LINE_CHUNK
    }
}

/**
 * The live documents of each type, from the rows the database counts (Milestone R, R.5): a stored id the type list does not know is
 * counted as [DocumentType.UNKNOWN], as the document itself is, and two rows of one type are added together.
 */
internal fun typeCountsOf(rows: List<DocumentTypeCountRow>): Map<DocumentType, Int> =
    rows.groupBy { DocumentType.fromId(it.docType) }.mapValues { (_, same) -> same.sumOf { it.count } }
