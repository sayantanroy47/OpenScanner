// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.table.DocumentTablesStage
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.ocr.table.Table
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * What a destination reads from the library to make a file that is more than the exported one: a Google Doc's text, a Google
 * Sheet's tables (FR-SND-014). A seam, so the conversions are tested without a database.
 */
interface DocumentContent {
    /** The document, or null when it is gone. */
    suspend fun document(id: DocumentId): Document?

    /** The recognised text of each page, in page order; an empty string for a page with none. */
    suspend fun pageTexts(id: DocumentId): List<String>

    /** The tables recorded for each page, in page order; an empty list for a page with none. */
    suspend fun pageTables(id: DocumentId): List<List<Table>>
}

/** [DocumentContent] read from the library: the repository, the recognised text and the recorded tables of each page. */
@ContributesBinding(AppScope::class, binding = binding<DocumentContent>())
@SingleIn(AppScope::class)
class LibraryDocumentContent
    @Inject
    constructor(
        private val documents: DocumentRepository,
        // Lazy, both: the OCR engine behind them is heavy to build, and this is built with the destination list even when nothing is sent.
        private val ocr: Lazy<OcrJob>,
        private val tables: Lazy<DocumentTablesStage>,
    ) : DocumentContent {
        override suspend fun document(id: DocumentId): Document? = documents.document(id)

        override suspend fun pageTexts(id: DocumentId): List<String> = documents.pages(id).map { page -> ocr.value.textOf(page) }

        override suspend fun pageTables(id: DocumentId): List<List<Table>> =
            documents.pages(id).map { page -> tables.value.tablesOf(page)?.tables.orEmpty() }
    }
