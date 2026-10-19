// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.provider.impl

import app.openscanner.core.model.Document

/** One document as the system's search index holds it (M7 7.5, FR-INT-006). */
data class AppSearchRecord(
    /** The document's id, which is also the index's id for it, so a later write replaces the row. */
    val id: String,
    val title: String,
    /** When the document was created, in epoch milliseconds. */
    val createdMillis: Long,
    /** The document type's id, such as `receipt`. */
    val docType: String,
    /** The first [AppSearchRecords.TEXT_CHARS] characters of its recognised text. */
    val text: String,
)

/**
 * The mapping from a library document to what the system's index holds, and the fingerprint that says whether a document has changed
 * since it was written (M7 7.5, FR-INT-006). Pure, so the rules are tested without the index.
 */
object AppSearchRecords {
    /** How much of a document's text the index keeps. The rest is found by opening the document, not by the system's search. */
    const val TEXT_CHARS = 500

    /**
     * The record for [document], with [text] as its recognised text. Null for a trashed document or one the person marked sensitive:
     * neither is put where the system can read it.
     */
    fun of(document: Document, text: String): AppSearchRecord? {
        if (!isIndexable(document)) return null
        return AppSearchRecord(
            id = document.id.value,
            title = document.title,
            createdMillis = document.createdAt.toEpochMilliseconds(),
            docType = document.docType.id,
            text = text.take(TEXT_CHARS),
        )
    }

    /** True when the document may be put in the system's index at all. */
    fun isIndexable(document: Document): Boolean = !document.isTrashed && !document.sensitive

    /**
     * What a document looks like to the index: its title, when it was last changed, its page count and its processing state. A document
     * whose fingerprint has not changed is not written again. The processing state is in it, so a document whose text is read after it
     * was first written is written again with the text.
     */
    fun fingerprint(document: Document): String =
        listOf(
            document.title,
            document.updatedAt.toEpochMilliseconds().toString(),
            document.pageCount.toString(),
            document.processingState.name,
        ).joinToString(separator = "\u001f")

    /**
     * The text of the pages read so far, in page order, joined with a line break and cut at [TEXT_CHARS]. The caller reads pages in
     * order and stops once [isFull] is true, so a long document is not read past what the index keeps.
     */
    fun leadingText(pageTexts: List<String>): String {
        val text = StringBuilder()
        for (pageText in pageTexts) {
            if (pageText.isEmpty()) continue
            if (text.isNotEmpty()) text.append('\n')
            text.append(pageText)
        }
        return text.toString().take(TEXT_CHARS)
    }

    /** True once [text] holds as much as the index keeps, so no further page is needed. */
    fun isFull(text: String): Boolean = text.length >= TEXT_CHARS
}
