// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.common.OsResult
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.Warranty
import java.io.InputStream

/**
 * The money features' use cases as the screens' ViewModels see them (M2 6.2). [MoneyActions] is the one implementation; a ViewModel test
 * passes a small fake of this interface, so the seam is the only thing faked.
 */
interface MoneyUseCases {
    /** Reads a document's receipt from its text and its payment code, keeps the read, and returns it. */
    suspend fun readDocument(documentId: DocumentId): FinancialRead?

    /** What was read from a document before, or null when it has not been read. */
    suspend fun readingOf(documentId: DocumentId): FinancialRead?

    /** Reads an e-invoice from a file at [path]: an XML file, or a PDF that carries one. Nothing is saved. */
    suspend fun readInvoiceFile(path: String): FinancialRead?

    /** Copies a picked file into the app's folder and returns its path. */
    suspend fun stageInvoice(source: InputStream, extension: String, now: Long): OsResult<String>

    /**
     * Writes [report] in [format] to the share folder and returns its path. A PDF may carry the receipts of the report's entries as an
     * appendix, one page per receipt, when [includeReceipts] is set.
     */
    suspend fun writeReport(
        report: ExpenseReport,
        format: LedgerFormat,
        categoryName: (ExpenseCategoryId?) -> String,
        uncategorised: String,
        title: String,
        labels: ReportLabels,
        includeReceipts: Boolean,
    ): OsResult<String>

    /** The claim pack of [warranty] as a ZIP in the share folder, and its path. */
    suspend fun claimPack(warranty: Warranty, labels: ReportLabels): OsResult<String>
}
