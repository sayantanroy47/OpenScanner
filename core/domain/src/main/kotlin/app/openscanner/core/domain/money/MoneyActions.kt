// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.data.money.FinancialReadRepository
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.Warranty
import app.openscanner.engine.pdf.PdfEmbeddedFiles
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.time.LocalDate
import java.util.Locale

/** The longest extension a staged file keeps; a real one is three or four letters. */
private const val MAX_EXTENSION: Int = 5

/** The formats a ledger report is written in. */
enum class LedgerFormat(val extension: String) {
    CSV("csv"),
    XLSX("xlsx"),
    PDF("pdf"),
}

/**
 * The words the PDFs are written with. The screens pass their localised strings in, so this module stays free of resources and each
 * PDF reads in the person's language.
 */
data class ReportLabels(
    val reportHeading: String,
    val period: String,
    val entries: String,
    val totals: String,
    val date: String,
    val vendor: String,
    val category: String,
    val amount: String,
    val warrantyHeading: String,
    val product: String,
    val model: String,
    val serial: String,
    val purchased: String,
    val months: String,
    val expires: String,
    val status: String,
    val statusActive: String,
    val statusSoon: String,
    val statusExpired: String,
    val item: String,
    val detail: String,
    val receipt: String,
    val photo: String,
    val linked: String,
    val notLinked: String,
    val generated: String,
)

/**
 * The money features' use cases (M2 6.2, FR-AI-008 to FR-AI-013, FR-CNV-015): reading a document's receipt, reading an e-invoice file, and
 * writing a ledger report or a claim pack. Each one takes its inputs from the repositories and writes its output through [FileStore], so
 * the screens never touch a file or a database themselves.
 */
class MoneyActions(
    private val documents: DocumentRepository,
    private val ocr: OcrJob,
    private val reads: FinancialReadRepository,
    private val exports: ExportDocument,
    private val pdfWriter: ReportPdfWriter,
    private val embeddedFiles: PdfEmbeddedFiles,
    private val fileStore: FileStore,
    private val dispatchers: AppDispatchers,
    private val locale: () -> Locale = { Locale.getDefault() },
    private val today: () -> LocalDate = { LocalDate.now() },
) {
    /**
     * Reads a document's receipt from the text its pages carry, and from the payment code in its barcode when one was read. The embedded
     * code is ground truth, so its values replace the text's guesses. The read is kept for the document and returned.
     */
    suspend fun readDocument(documentId: DocumentId): FinancialRead? = withContext(dispatchers.io) {
        val document = documents.document(documentId) ?: return@withContext null
        val pages = documents.pages(documentId).mapNotNull { page ->
            ocr.readRecorded(page)?.let { ExtractionPage(page.id.value, page.index, it) }
        }
        val fromText = ReceiptReader.read(pages, locale(), today())
        val embedded = document.barcode?.let { PaymentCodes.read(it) }
        val read = if (embedded != null) FinancialOverlay.merge(fromText, embedded) else fromText
        // A failed save leaves the read on screen all the same; it is simply read again the next time the document is opened.
        reads.save(documentId, read)
        read
    }

    /** What was read from a document before, or null when it has not been read. */
    suspend fun readingOf(documentId: DocumentId): FinancialRead? = reads.read(documentId)

    /**
     * Copies a file the person picked (an e-invoice) into the app's own folder, so it can be read by path. Returns that path. The copy is
     * named by the time it was made, and its extension is kept so a PDF is recognised as one.
     */
    suspend fun stageInvoice(source: InputStream, extension: String, now: Long): OsResult<String> = withContext(dispatchers.io) {
        val safe = extension.lowercase().filter { it.isLetterOrDigit() }.take(MAX_EXTENSION).ifEmpty { "xml" }
        fileStore.writeAtomically(fileStore.sharedFile("invoice-$now.$safe"), source)
    }

    /**
     * Reads an e-invoice from a file the person chose: an XML file, or a PDF that carries one (ZUGFeRD, Factur-X, XRechnung). Nothing is
     * saved; the read is shown, and the person decides whether it becomes a ledger entry. Null when the file holds no e-invoice.
     */
    suspend fun readInvoiceFile(path: String): FinancialRead? = withContext(dispatchers.io) {
        val file = File(path)
        if (!file.isFile || file.length() > EInvoiceReader.MAX_BYTES) return@withContext null
        if (file.name.endsWith(".pdf", ignoreCase = true)) {
            EInvoiceReader.fromAttachments(embeddedFiles.read(path))
        } else {
            EInvoiceReader.read(file.readBytes())
        }
    }

    /**
     * Writes [report] as a file in the share folder and returns its path. [categoryName] names each category; [uncategorised] names the
     * entries that have none. [title] is the PDF's document title; the rest of the wording comes from [labels].
     */
    suspend fun writeReport(
        report: ExpenseReport,
        format: LedgerFormat,
        categoryName: (ExpenseCategoryId?) -> String,
        uncategorised: String,
        title: String,
        labels: ReportLabels,
    ): OsResult<String> = withContext(dispatchers.io) {
        val target = fileStore.sharedFile("expenses-${report.range.from}-${report.range.to}.${format.extension}")
        when (format) {
            LedgerFormat.CSV -> fileStore.writeAtomically(target, LedgerExport.csv(report, categoryName))
            LedgerFormat.XLSX -> fileStore.writeAtomically(target, LedgerExport.xlsx(report, categoryName))
            LedgerFormat.PDF -> {
                val pages = ReportPages.ledger(report, categoryName, uncategorised, labels)
                when (val written = pdfWriter.write(target.absolutePath, title, pages)) {
                    is PdfWriteResult.Written -> OsResult.success(target.absolutePath)
                    is PdfWriteResult.Failed -> OsResult.failure(OsError.Failed(written.reasonKey, written.cause))
                }
            }
        }
    }

    /**
     * The claim pack of [warranty] (FR-AI-013): a claim sheet, and the receipt and product photograph the warranty links, as a ZIP in the
     * share folder. A linked document that is gone, or will not export, is left out of the pack rather than failing it.
     */
    suspend fun claimPack(warranty: Warranty, labels: ReportLabels): OsResult<String> = withContext(dispatchers.io) {
        val receipt = warranty.receiptDocumentId?.let { attachmentOf(it) }
        val photo = warranty.photoDocumentId?.let { attachmentOf(it) }
        val sheetFile = fileStore.sharedFile("claim-${warranty.id.value}-sheet.pdf")
        val sheet = pdfWriter.write(
            sheetFile.absolutePath,
            warranty.product,
            ReportPages.claimSheet(warranty, today(), receipt != null, photo != null, labels),
        )
        if (sheet is PdfWriteResult.Failed) return@withContext OsResult.failure(OsError.Failed(sheet.reasonKey, sheet.cause))
        val entries = ArrayList<ClaimPack.Entry>()
        entries += ClaimPack.Entry(ClaimPack.Names.SHEET, sheetFile.readBytes())
        receipt?.let { entries += ClaimPack.Entry(ClaimPack.Names.RECEIPT, it) }
        photo?.let { entries += ClaimPack.Entry(ClaimPack.Names.PHOTO, it) }
        val target = fileStore.sharedFile("claim-${warranty.id.value}.zip")
        fileStore.writeAtomically(target, ClaimPack.zip(entries))
    }

    /** A document exported as a PDF, read back as bytes, or null when the document is gone or will not export. */
    private suspend fun attachmentOf(documentId: DocumentId): ByteArray? {
        val document = documents.document(documentId) ?: return null
        val artifact = exports.export(document, ExportSpec(format = ExportFormat.PDF)).getOrNull() ?: return null
        return File(artifact.path).takeIf { it.isFile }?.readBytes()
    }
}

/** The pages of the PDFs this module writes, laid out by [ReportLayout] from plain values. */
internal object ReportPages {
    fun ledger(
        report: ExpenseReport,
        categoryName: (ExpenseCategoryId?) -> String,
        uncategorised: String,
        labels: ReportLabels,
    ): List<ReportPage> {
        val rows = report.entries.map { entry ->
            listOf(
                entry.occurredOn.toString(),
                entry.vendor,
                entry.categoryId?.let { categoryName(it) }?.takeIf { it.isNotEmpty() } ?: uncategorised,
                entry.currency + " " + MoneyFormat.plain(entry.amountMinor, entry.currency),
            )
        }
        val footer = report.totalsByCurrency.map { (currency, total) ->
            listOf("", labels.totals, "", currency + " " + MoneyFormat.plain(total, currency))
        }
        val summary = buildList {
            add(labels.period to "${report.range.from} - ${report.range.to}")
            add(labels.entries to report.count.toString())
            report.byCategory.forEach { category ->
                category.totalsByCurrency.forEach { (currency, total) ->
                    add("${category.name} ($currency)" to MoneyFormat.plain(total, currency))
                }
            }
        }
        return ReportLayout.paginate(
            title = labels.reportHeading,
            subtitle = labels.period + ": " + report.range.from + " - " + report.range.to,
            summary = summary,
            columns = listOf(
                ReportColumn(labels.date, 2f),
                ReportColumn(labels.vendor, 3f),
                ReportColumn(labels.category, 2f),
                ReportColumn(labels.amount, 2f, alignRight = true),
            ),
            rows = rows,
            footer = footer,
        )
    }

    fun claimSheet(
        warranty: Warranty,
        today: LocalDate,
        hasReceipt: Boolean,
        hasPhoto: Boolean,
        labels: ReportLabels,
    ): List<ReportPage> {
        val status = when (WarrantyStatuses.of(warranty, today)) {
            WarrantyStatus.ACTIVE -> labels.statusActive
            WarrantyStatus.EXPIRING_SOON -> labels.statusSoon
            WarrantyStatus.EXPIRED -> labels.statusExpired
        }
        val linked = labels.linked
        val missing = labels.notLinked
        return ReportLayout.paginate(
            title = warranty.product,
            subtitle = labels.warrantyHeading,
            summary = listOf(
                labels.model to warranty.model.ifEmpty { "-" },
                labels.serial to warranty.serial.ifEmpty { "-" },
                labels.purchased to warranty.purchasedOn.toString(),
                labels.months to warranty.months.toString(),
                labels.expires to warranty.expiresOn.toString(),
                labels.status to status,
            ),
            columns = listOf(
                ReportColumn(labels.item, 2f),
                ReportColumn(labels.detail, 3f),
            ),
            rows = listOf(
                listOf(labels.receipt, if (hasReceipt) linked else missing),
                listOf(labels.photo, if (hasPhoto) linked else missing),
                listOf(labels.generated, today.toString()),
            ),
        )
    }
}
