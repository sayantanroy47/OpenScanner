// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.money.ExpenseReport
import app.openscanner.core.domain.money.LedgerFormat
import app.openscanner.core.domain.money.MoneyUseCases
import app.openscanner.core.domain.money.ReportLabels
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.Warranty
import java.io.InputStream

/**
 * A stand-in for the money use cases at their seam (M2 6.2 tests): it returns what a test sets and records what it was asked. Nothing here
 * reads a file, runs OCR or writes a PDF; the production [MoneyUseCases] is not used in these tests.
 */
class FakeMoneyUseCases : MoneyUseCases {
    /** What reading a document returns. Null means the document has nothing to read. */
    var documentRead: FinancialRead? = null

    /** What reading a file returns. Null means the file holds no e-invoice. */
    var fileRead: FinancialRead? = null

    /** What writing a report returns. */
    var reportResult: OsResult<String> = OsResult.success("/shared/report.pdf")

    /** What making a claim pack returns. */
    var packResult: OsResult<String> = OsResult.success("/shared/claim.zip")

    /** The format of each report written, in order. */
    val reportFormats = mutableListOf<LedgerFormat>()

    /** Whether each written report asked for the receipts appendix, in order. */
    val reportReceipts = mutableListOf<Boolean>()

    /** The warranties a claim pack was made for. */
    val packedWarranties = mutableListOf<Warranty>()

    override suspend fun readDocument(documentId: DocumentId): FinancialRead? = documentRead

    override suspend fun readingOf(documentId: DocumentId): FinancialRead? = documentRead

    override suspend fun readInvoiceFile(path: String): FinancialRead? = fileRead

    override suspend fun stageInvoice(source: InputStream, extension: String, now: Long): OsResult<String> =
        OsResult.success("/shared/invoice-$now.$extension")

    override suspend fun writeReport(
        report: ExpenseReport,
        format: LedgerFormat,
        categoryName: (ExpenseCategoryId?) -> String,
        uncategorised: String,
        title: String,
        labels: ReportLabels,
        includeReceipts: Boolean,
    ): OsResult<String> {
        reportFormats += format
        reportReceipts += includeReceipts
        return reportResult
    }

    override suspend fun claimPack(warranty: Warranty, labels: ReportLabels): OsResult<String> {
        packedWarranties += warranty
        return packResult
    }
}
